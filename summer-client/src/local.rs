//! Every file access starts at a directory descriptor. Never dereference a project symlink.
use anyhow::{ensure, Result};
use rustix::fs::{self as fs, AtFlags, Dir, FileType, Mode, OFlags};
use rustix::io::Errno;
use sha2::{Digest, Sha256};
use std::{
    collections::BTreeSet,
    fs::File,
    io::{Read, Write},
    os::unix::fs::MetadataExt,
    path::Path,
};

pub fn safe(name: &str) -> bool {
    valid_component(name)
        && !name.trim().is_empty()
        && name.len() <= 255
        && !name.contains([':', '"'])
}

pub fn include(name: &str, exclude: &[String]) -> bool {
    let lower = name.to_lowercase();
    safe(name)
        && !exclude.iter().any(|x| x.eq_ignore_ascii_case(name))
        && !matches!(
            lower.as_str(),
            "node_modules"
                | "target"
                | "dist"
                | "build"
                | "__pycache__"
                | "venv"
                | "vendor"
                | "coverage"
                | "backups"
                | "credentials"
                | "credentials.json"
                | "secrets.json"
                | "id_rsa"
                | "id_ed25519"
                | "desktop.ini"
        )
        && ![
            ".crt",
            ".pem",
            ".key",
            ".p12",
            ".pfx",
            ".jks",
            ".keystore",
            ".kdbx",
            ".env",
            ".sqlite",
            ".sqlite3",
            ".db",
            ".pyc",
        ]
        .iter()
        .any(|suffix| lower.ends_with(suffix))
}

fn flags() -> OFlags {
    OFlags::RDONLY | OFlags::NOFOLLOW | OFlags::CLOEXEC | OFlags::DIRECTORY
}

pub struct Root(pub(crate) File);
impl Root {
    pub fn open(path: &Path) -> Result<Self> {
        ensure!(
            path.is_absolute()
                && !path
                    .components()
                    .any(|p| p == std::path::Component::ParentDir),
            "根目录无效"
        );
        let mut dir = File::open("/")?;
        for part in path.components().skip(1) {
            dir = fs::openat(&dir, part.as_os_str(), flags(), Mode::empty())?.into();
        }
        Ok(Self(dir))
    }

    pub fn descend(&self, parts: &[String]) -> Result<File> {
        let mut dir = self.0.try_clone()?;
        for part in parts {
            ensure!(valid_component(part), "目录名无效");
            dir = child(&dir, part)?;
        }
        Ok(dir)
    }

    pub fn list(&self, exclude: &[String]) -> Result<BTreeSet<String>> {
        let mut out = BTreeSet::new();
        fn walk(
            dir: &File,
            prefix: &str,
            exclude: &[String],
            out: &mut BTreeSet<String>,
        ) -> Result<()> {
            ensure!(
                prefix.len() <= 1024 && prefix.matches('/').count() < 32,
                "目录层级或路径超限"
            );
            for entry in Dir::read_from(dir)? {
                let entry = entry?;
                let name = entry.file_name().to_str()?;
                if !include(name, exclude) {
                    continue;
                }
                let info = fs::statat(dir, name, AtFlags::SYMLINK_NOFOLLOW)?;
                match FileType::from_raw_mode(info.st_mode) {
                    FileType::Directory => {
                        let child = child(dir, name)?;
                        walk(&child, &format!("{prefix}{name}/"), exclude, out)?;
                    }
                    FileType::RegularFile if info.st_nlink == 1 => {
                        out.insert(format!("{prefix}{name}"));
                    }
                    _ => {}
                }
            }
            Ok(())
        }
        walk(&self.0, "", exclude, &mut out)?;
        Ok(out)
    }

    fn parent<'a>(&self, key: &'a str, create: bool) -> Result<(File, &'a str)> {
        ensure!(key.split('/').all(safe), "文件路径无效");
        let mut dir = self.0.try_clone()?;
        let mut parts = key.split('/');
        let name = parts.next_back().unwrap();
        for part in parts {
            if create {
                match fs::mkdirat(&dir, part, Mode::RWXU) {
                    Ok(()) | Err(Errno::EXIST) => {}
                    Err(e) => return Err(e.into()),
                }
            }
            dir = child(&dir, part)?;
        }
        Ok((dir, name))
    }

    pub fn stamp(&self, key: &str) -> Result<String> {
        let (dir, name) = self.parent(key, false)?;
        let m = regular(&dir, name)?.metadata()?;
        Ok(format!(
            "{}:{}:{}:{}:{}:{}:{}",
            m.dev(),
            m.ino(),
            m.len(),
            m.mtime(),
            m.mtime_nsec(),
            m.ctime(),
            m.ctime_nsec()
        ))
    }

    pub fn snapshot(&self, key: &str) -> Result<(File, String)> {
        let (dir, name) = self.parent(key, false)?;
        let file = regular(&dir, name)?;
        let before = file.metadata()?;
        let mut tmp = tempfile::tempfile()?;
        let hash = copy_hash(&file, &mut tmp)?;
        let after = file.metadata()?;
        ensure!(
            before.len() == tmp.metadata()?.len()
                && before.modified()? == after.modified()?
                && before.ctime() == after.ctime()
                && before.ctime_nsec() == after.ctime_nsec(),
            "同步时文件发生变化，请重试"
        );
        Ok((tmp, hash))
    }

    pub fn publish(&self, key: &str, mut src: File, hash: &str, prior: Option<&str>) -> Result<()> {
        use std::io::Seek;
        src.rewind()?;
        let (dir, name) = self.parent(key, true)?;
        publish_new(&dir, name, &mut src, Some(hash), prior)
    }
}

// File browsing and sync share descriptor-relative access. Only sync filters
// build products, private file extensions and repository-specific names.
pub fn valid_component(name: &str) -> bool {
    !name.is_empty()
        && !name.starts_with('.')
        && !name.contains(['/', '\\'])
        && !name.chars().any(char::is_control)
}

fn child(dir: &File, name: &str) -> Result<File> {
    Ok(fs::openat(dir, name, flags(), Mode::empty())?.into())
}

pub fn add(dir: &File, name: &str, data: &[u8]) -> Result<()> {
    publish_new(dir, name, data, None, None)
}

fn publish_new(
    dir: &File,
    name: &str,
    mut src: impl Read,
    expected: Option<&str>,
    prior: Option<&str>,
) -> Result<()> {
    let mut random = [0; 16];
    getrandom::getrandom(&mut random).map_err(|_| anyhow::anyhow!("无法生成临时文件名"))?;
    let tmp = format!(".summer-part-{:032x}", u128::from_le_bytes(random));
    let mut target: File = fs::openat(
        dir,
        tmp.as_str(),
        OFlags::CREATE | OFlags::EXCL | OFlags::WRONLY | OFlags::NOFOLLOW,
        Mode::RUSR | Mode::WUSR,
    )?
    .into();
    let result = (|| -> Result<()> {
        if let Some(hash) = expected {
            ensure!(
                copy_hash(&mut src, &mut target)? == hash,
                "下载文件校验失败"
            );
        } else {
            std::io::copy(&mut src, &mut target)?;
        }
        target.sync_all()?;
        if let Some(old) = prior {
            let original = regular(dir, name)?;
            ensure!(
                copy_hash(&original, std::io::sink())? == old,
                "本机文件已经变化"
            );
            // Move the actual incumbent into a fresh private history directory.
            // Never unlink the live path after comparing a potentially stale inode.
            let backup = format!(".summer-prev-{}-{}", original.metadata()?.ino(), old);
            fs::mkdirat(dir, backup.as_str(), Mode::RWXU)?;
            let history: File = fs::openat(dir, backup.as_str(), flags(), Mode::empty())?.into();
            fs::renameat(dir, name, &history, name)?;
            let commit = (|| -> Result<()> {
                let moved = regular(&history, name)?;
                ensure!(
                    moved.metadata()?.ino() == original.metadata()?.ino()
                        && copy_hash(moved, std::io::sink())? == old,
                    "下载时本机文件已发生变化"
                );
                fs::linkat(dir, tmp.as_str(), dir, name, AtFlags::empty())?;
                Ok(())
            })();
            if let Err(e) = commit {
                // A concurrent new file wins. Retain the previous copy in history.
                if fs::linkat(&history, name, dir, name, AtFlags::empty()).is_ok() {
                    fs::unlinkat(&history, name, AtFlags::empty())?;
                    fs::unlinkat(dir, backup.as_str(), AtFlags::REMOVEDIR)?;
                }
                return Err(e);
            }
        } else {
            fs::linkat(dir, tmp.as_str(), dir, name, AtFlags::empty())?;
        }
        Ok(())
    })();
    fs::unlinkat(dir, tmp.as_str(), AtFlags::empty())?;
    result
}

pub fn regular(dir: &File, name: &str) -> Result<File> {
    let file: File = fs::openat(
        dir,
        name,
        OFlags::RDONLY | OFlags::NOFOLLOW | OFlags::NONBLOCK | OFlags::CLOEXEC,
        Mode::empty(),
    )?
    .into();
    let meta = file.metadata()?;
    if !meta.is_file() || meta.nlink() != 1 {
        return Err(std::io::Error::new(
            std::io::ErrorKind::PermissionDenied,
            "只可访问没有硬链接的普通文件",
        )
        .into());
    }
    Ok(file)
}

pub fn copy_hash(mut src: impl Read, mut dst: impl Write) -> Result<String> {
    let mut sha = Sha256::new();
    let mut buf = [0u8; 65536];
    loop {
        let n = src.read(&mut buf)?;
        if n == 0 {
            break;
        }
        dst.write_all(&buf[..n])?;
        sha.update(&buf[..n]);
    }
    Ok(format!("{:x}", sha.finalize()))
}

/// Directory chooser, independent of repository sync exclusions.
pub fn folders(path: &Path) -> Result<Vec<String>> {
    let root = Root::open(path)?;
    let mut names = Vec::new();
    for entry in Dir::read_from(&root.0)? {
        let entry = entry?;
        let Ok(name) = entry.file_name().to_str() else {
            continue;
        };
        if !valid_component(name) {
            continue;
        }
        let info = match fs::statat(&root.0, name, AtFlags::SYMLINK_NOFOLLOW) {
            Err(Errno::NOENT) => continue,
            other => other?,
        };
        if FileType::from_raw_mode(info.st_mode) == FileType::Directory {
            ensure!(names.len() < 5000, "目录项目过多");
            names.push(name.to_owned());
        }
    }
    names.sort();
    Ok(names)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{fs, os::unix::fs::symlink};

    #[test]
    fn listing_and_open_share_the_same_sandbox() -> Result<()> {
        let tmp = tempfile::tempdir()?;
        let dir = tmp.path().canonicalize()?;
        let root = Root::open(&dir)?;
        for key in [
            "报告.md",
            ".env",
            "private.pem",
            "Credentials.json",
            "ignored.txt",
            "linked",
        ] {
            fs::write(dir.join(key), "data")?;
        }
        fs::hard_link(dir.join("linked"), dir.join("other"))?;
        symlink("/etc", dir.join("alias"))?;
        assert_eq!(
            root.list(&["ignored.txt".into()])?,
            BTreeSet::from(["报告.md".to_string()])
        );
        for key in ["alias/hosts", "../data", "linked", "/etc/hosts", ".env"] {
            assert!(root.snapshot(key).is_err());
        }
        assert!(root.parent("alias/file", true).is_err());
        Ok(())
    }
    #[test]
    fn publication_checks_hash_and_base_and_preserves_a_previous_revision() -> Result<()> {
        let tmp = tempfile::tempdir()?;
        let dir = tmp.path().canonicalize()?;
        let root = Root::open(&dir)?;
        let source = |content: &str| -> Result<File> {
            let mut f = tempfile::tempfile()?;
            f.write_all(content.as_bytes())?;
            Ok(f)
        };
        let a = copy_hash(&b"old"[..], std::io::sink())?;
        let b = copy_hash(&b"new"[..], std::io::sink())?;
        let key = "sub/doc.txt";
        root.publish(key, source("old")?, &a, None)?;
        assert!(root.publish(key, source("new")?, &b, None).is_err());
        assert!(root.publish(key, source("new")?, &b, Some(&b)).is_err());
        assert!(root.publish(key, source("bad")?, &b, Some(&a)).is_err());
        assert_eq!(fs::read(dir.join(key))?, b"old");
        root.publish(key, source("new")?, &b, Some(&a))?;
        assert_eq!(fs::read(dir.join(key))?, b"new");
        let prev = fs::read_dir(dir.join("sub"))?
            .flatten()
            .find(|e| e.path().is_dir())
            .unwrap();
        assert_eq!(fs::read(prev.path().join("doc.txt"))?, b"old");
        Ok(())
    }
}
