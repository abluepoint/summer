use crate::{
    local::Root,
    remote::{split_version, Remote},
    Config, Mode,
};
use anyhow::{ensure, Context, Result};
use rusqlite::{params, Connection, OptionalExtension};
use sha2::{Digest, Sha256};
use std::{collections::BTreeSet, path::Path};

#[derive(Debug, PartialEq, Eq)]
enum Change {
    Same,
    Upload,
    Download,
    Conflict,
    Ignore,
}

fn decide(mode: Mode, base: Option<&str>, local: Option<&str>, cloud: Option<&str>) -> Change {
    use Change::*;
    if local == cloud {
        return Same;
    }
    match (local, cloud) {
        // A missing copy of an already synchronized file might be an intentional
        // deletion. Do not propagate or silently undo it.
        (None, _) | (_, None) if base.is_some() => Conflict,
        (Some(_), None) if mode != Mode::Download => Upload,
        (None, Some(_)) if mode != Mode::Upload => Download,
        (Some(_), Some(_)) if base == cloud && mode != Mode::Download => Upload,
        (Some(_), Some(_)) if base == local && mode != Mode::Upload => Download,
        (Some(_), Some(_)) => Conflict,
        _ => Ignore,
    }
}

pub struct Client<'a> {
    cfg: &'a Config,
    db: Connection,
    scope: String,
    owner: Option<String>,
}

impl<'a> Client<'a> {
    pub fn new(cfg: &'a Config, state: &Path) -> Result<Self> {
        let db = Connection::open(state.join("sync.sqlite"))?;
        db.execute_batch("CREATE TABLE IF NOT EXISTS files(
              scope TEXT, path TEXT, hash TEXT NOT NULL, version INTEGER NOT NULL,
              size INTEGER NOT NULL, synced INTEGER NOT NULL, PRIMARY KEY(scope,path));
            CREATE TABLE IF NOT EXISTS stamps(
              scope TEXT,path TEXT,stamp TEXT,PRIMARY KEY(scope,path));
            CREATE TABLE IF NOT EXISTS uploads(
              scope TEXT,path TEXT,hash TEXT,upload_id TEXT NOT NULL,PRIMARY KEY(scope,path,hash));")?;
        let mapping = (
            &cfg.server,
            &cfg.tenant_id,
            &cfg.runtime_id,
            &cfg.project_id,
            &cfg.local_directory,
            &cfg.repository_id,
            &cfg.repository_directory,
        );
        let scope = format!("{:x}", Sha256::digest(serde_json::to_vec(&mapping)?));
        Ok(Self {
            cfg,
            db,
            scope,
            owner: None,
        })
    }

    pub fn status(&self) -> Result<()> {
        let (count,bytes,time):(i64,i64,i64)=self.db.query_row(
            "SELECT count(*),coalesce(sum(size),0),coalesce(max(synced),0) FROM files WHERE scope=?",
            [&self.scope],|r|Ok((r.get(0)?,r.get(1)?,r.get(2)?)))?;
        let pending: i64 = self.db.query_row(
            "SELECT count(*) FROM uploads WHERE scope=?",
            [&self.scope],
            |r| r.get(0),
        )?;
        println!("文件 {count}，字节 {bytes}，待续传 {pending}，最后确认时间戳 {time}");
        Ok(())
    }

    pub fn run(&mut self, plan: bool, quick: bool) -> Result<usize> {
        let mut remote = Remote::connect(self.cfg, &mut self.owner)?;
        let cloud = remote.list()?;
        let root = Root::open(&self.cfg.local_directory)?;
        let files = root.list(&self.cfg.exclude)?;
        let keys: BTreeSet<_> = files.iter().chain(cloud.keys()).collect();
        let (mut up, mut down, mut conflicts) = (0, 0, 0);
        for key in keys {
            ensure!(
                split_version(key).1 == 0,
                "本机文件使用了保留的版本后缀：{key}"
            );
            let base: Option<(String, u32)> = self
                .db
                .query_row(
                    "SELECT hash,version FROM files WHERE scope=? AND path=?",
                    params![self.scope, key],
                    |row| Ok((row.get(0)?, row.get(1)?)),
                )
                .optional()?;
            let prev = base.as_ref().map(|(h, _)| h.as_str());
            let obj = cloud.get(key);
            if obj.is_none() && self.cfg.mode == Mode::Download
                || !files.contains(key) && self.cfg.mode == Mode::Upload
            {
                continue;
            }
            // Watch notifications may cover a whole tree. Only skip hashing if the
            // previous successful checkpoint still describes this inode and revision.
            let stamp = files.contains(key).then(|| root.stamp(key)).transpose()?;
            if let (true, Some(_), Some(_), Some(current)) = (quick, &base, &stamp, obj) {
                let hit: bool = self.db.query_row(
                    "SELECT EXISTS(SELECT 1 FROM stamps s JOIN files f USING(scope,path)
                        WHERE scope=? AND path=? AND stamp=? AND f.version=? AND f.size=?)",
                    params![self.scope, key, stamp, current.version, current.size],
                    |r| r.get(0),
                )?;
                if hit {
                    continue;
                }
            }
            let mut snapshot = files
                .contains(key)
                .then(|| root.snapshot(key))
                .transpose()
                .with_context(|| format!("读取 {key}"))?;
            let local = snapshot.as_ref().map(|(_, h)| h.as_str());
            let mut version = obj.map_or(0, |o| o.version);
            let digest = obj.map(|o| remote.hash(&o.key)).transpose()?;
            let decision = if base.as_ref().is_some_and(|(_, v)| *v > version) {
                Change::Conflict
            } else {
                decide(self.cfg.mode, prev, local, digest.as_deref())
            };
            if decision == Change::Ignore {
                continue;
            }
            if decision == Change::Conflict {
                conflicts += 1;
                eprintln!("保留双方版本 {key}");
                continue;
            }
            let (hash, size) = match decision {
                Change::Upload => {
                    let (file, hash) = snapshot.as_mut().unwrap();
                    let path = if obj.is_none() {
                        key.clone()
                    } else {
                        version += 1;
                        ensure!(version <= 99999999, "超出版本上限");
                        format!("{key}.summer-v{version:08}")
                    };
                    println!("上传 {path}");
                    up += 1;
                    if plan {
                        continue;
                    }
                    self.db.execute(
                        "INSERT OR IGNORE INTO uploads VALUES(?,?,?,lower(hex(randomblob(16))))",
                        params![self.scope, path, hash.as_str()],
                    )?;
                    let id: String = self.db.query_row(
                        "SELECT upload_id FROM uploads WHERE scope=? AND path=? AND hash=?",
                        params![self.scope, path, hash.as_str()],
                        |r| r.get(0),
                    )?;
                    remote
                        .send(&path, file, hash, &id)
                        .with_context(|| format!("上传 {path}"))?;
                    (hash.to_owned(), file.metadata()?.len())
                }
                Change::Download => {
                    println!("下载 {key}");
                    down += 1;
                    if plan {
                        continue;
                    }
                    let object = obj.unwrap();
                    let hash = digest.unwrap();
                    root.publish(key, remote.fetch(object, &hash)?, &hash, local)?;
                    (hash, object.size)
                }
                Change::Same => {
                    if plan {
                        continue;
                    }
                    (digest.unwrap(), obj.unwrap().size)
                }
                _ => unreachable!(),
            };
            let tx = self.db.transaction()?;
            // A download replaces the old inode. Its stamp is rechecked on the next pass.
            tx.execute(
                "INSERT OR REPLACE INTO stamps VALUES(?,?,?)",
                params![self.scope, key, stamp],
            )?;
            tx.execute(
                "INSERT OR REPLACE INTO files VALUES(?,?,?,?,?,unixepoch())",
                params![self.scope, key, hash, version, size],
            )?;
            let path = if version == 0 {
                key.clone()
            } else {
                format!("{key}.summer-v{version:08}")
            };
            tx.execute(
                "DELETE FROM uploads WHERE scope=? AND path=?",
                params![self.scope, path],
            )?;
            tx.commit()?;
        }
        println!(
            "{}上传 {up}，下载 {down}，冲突 {conflicts}",
            if plan { "预览：" } else { "" }
        );
        Ok(conflicts)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn directional_policy_and_conflicts() {
        use Mode::*;
        let a = Some("a");
        let b = Some("b");
        let c = Some("c");
        for mode in [Upload, Download, Both] {
            assert_eq!(decide(mode, a, b, c), Change::Conflict);
            assert_eq!(decide(mode, None, a, b), Change::Conflict);
            assert_eq!(decide(mode, a, b, b), Change::Same);
            assert_eq!(decide(mode, a, None, a), Change::Conflict);
            assert_eq!(decide(mode, a, a, None), Change::Conflict);
        }
        assert_eq!(decide(Upload, None, None, b), Change::Ignore);
        assert_eq!(decide(Download, None, b, None), Change::Ignore);
        assert_eq!(decide(Both, a, b, a), Change::Upload);
        assert_eq!(decide(Both, a, a, b), Change::Download);
        assert_eq!(decide(Upload, a, a, b), Change::Conflict);
        assert_eq!(decide(Download, a, b, a), Change::Conflict);
    }
    #[test]
    fn only_reserved_revisions_are_folded() {
        assert_eq!(split_version("a.txt.summer-v00000012"), ("a.txt", 12));
        assert_eq!(split_version("a.txt.summer-v2"), ("a.txt.summer-v2", 0));
    }
}
