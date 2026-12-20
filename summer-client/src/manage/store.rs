use super::*;
use std::io::Write;
use std::os::unix::fs::{DirBuilderExt, MetadataExt};

pub(super) fn private_dir(path: &Path, create: bool) -> Result<PathBuf> {
    ensure!(path.is_absolute(), "目录须为绝对路径");
    if create && !path.exists() {
        fs::DirBuilder::new()
            .recursive(true)
            .mode(0o700)
            .create(path)?;
    }
    if let Ok(m) = path.symlink_metadata() {
        ensure!(
            m.is_dir()
                && m.uid() == rustix::process::getuid().as_raw()
                && m.mode() & 0o077 == 0
                && path.canonicalize()? == path,
            "配置目录必须是本人私有目录（0700）"
        );
    }
    Ok(path.to_owned())
}
pub(super) fn write(path: &Path, value: Option<&str>) -> Result<()> {
    let dir = private_dir(path.parent().context("配置目录无效")?, true)?;
    if let Some(text) = value {
        ensure!(text.len() <= 1024 * 1024, "配置过大");
        let mut tmp = tempfile::NamedTempFile::new_in(&dir)?;
        tmp.write_all(text.as_bytes())?;
        tmp.as_file().sync_all()?;
        tmp.persist(path)?;
    } else if path.try_exists()? {
        fs::remove_file(path)?;
    }
    Ok(())
}

pub(super) fn random_id() -> Result<String> {
    let mut bytes = [0u8; 16];
    getrandom::getrandom(&mut bytes).map_err(|_| anyhow::anyhow!("无法生成连接编号"))?;
    Ok(format!("{:032x}", u128::from_be_bytes(bytes)))
}
pub(super) fn utf(p: &Path) -> Result<&str> {
    p.to_str().context("路径编码无效")
}
pub(super) fn stem(p: &Path) -> Result<String> {
    let s = p
        .file_stem()
        .and_then(|s| s.to_str())
        .context("文件名无效")?;
    ensure!(
        !s.is_empty()
            && s.len() <= 128
            && s.chars().all(|c| c.is_alphanumeric() || "_-.".contains(c))
            && s != "."
            && s != "..",
        "配置文件名无效"
    );
    Ok(s.to_owned())
}
pub(super) fn read_json(p: &Path) -> Result<Value> {
    serde_json::from_str(&private(p)?).context("私有配置不是有效的 JSON")
}

pub(super) fn revision(paths: &[&Path]) -> Result<String> {
    use sha2::{Digest, Sha256};
    let mut h = Sha256::new();
    for p in paths {
        h.update(p.as_os_str().as_encoded_bytes());
        if p.try_exists()? {
            h.update([1]);
            h.update(private(p)?.as_bytes());
        } else {
            h.update([0]);
        }
    }
    Ok(format!("{:x}", h.finalize()))
}

struct Change {
    path: PathBuf,
    before: Option<String>,
    after: Option<String>,
}
#[derive(Default)]
pub(super) struct Changes(Vec<Change>);
impl Changes {
    pub fn read(&self, path: &Path) -> Result<String> {
        if let Some(c) = self.0.iter().find(|c| c.path == path) {
            return c.after.clone().context("文件已移除");
        }
        private(path)
    }
    pub fn put(&mut self, p: &Path, after: String) -> Result<()> {
        self.add(p, Some(after))
    }
    pub fn remove(&mut self, p: &Path) -> Result<()> {
        self.add(p, None)
    }
    fn add(&mut self, p: &Path, after: Option<String>) -> Result<()> {
        ensure!(
            p.is_absolute() && self.0.iter().all(|c| c.path != p),
            "配置路径冲突"
        );
        private_dir(p.parent().context("配置目录错误")?, false)?;
        let before = if p.try_exists()? {
            Some(private(p)?)
        } else {
            None
        };
        if before != after {
            self.0.push(Change {
                path: p.to_owned(),
                before,
                after,
            })
        }
        Ok(())
    }
    pub fn commit(&self, base: &Path) -> Result<()> {
        if self.0.is_empty() {
            return Ok(());
        }
        let backup = base.join("backups").join(random_id()?);
        let mut manifest = vec![];
        for (n, c) in self.0.iter().enumerate() {
            if let Some(old) = &c.before {
                let file = backup.join(n.to_string());
                write(&file, Some(old))?;
                ensure!(private(&file)? == *old, "备份校验失败");
            }
            manifest.push(json!({"path":c.path,"existed":c.before.is_some()}));
        }
        write(
            &backup.join("manifest"),
            Some(&serde_json::to_string(&manifest)?),
        )?;
        for (i, c) in self.0.iter().enumerate() {
            let result = (|| -> Result<()> {
                ensure!(
                    if let Some(old) = &c.before {
                        private(&c.path)? == *old
                    } else {
                        !c.path.try_exists()?
                    },
                    "配置已被其他程序修改"
                );
                write(&c.path, c.after.as_deref())
            })();
            if let Err(e) = result {
                self.restore(i)?;
                return Err(e);
            }
        }
        Ok(())
    }
    pub fn restore(&self, n: usize) -> Result<()> {
        for c in self.0.iter().take(n).rev() {
            ensure!(
                if let Some(expected) = &c.after {
                    private(&c.path)? == *expected
                } else {
                    !c.path.try_exists()?
                },
                "回退时发现外部修改，请检查私有备份"
            );
            write(&c.path, c.before.as_deref()).context("恢复失败，请检查私有备份")?;
        }
        Ok(())
    }
}
