use anyhow::{ensure, Context, Result};
use base64::{engine::general_purpose::STANDARD, Engine};
use serde_json::{json, Value};
use std::{
    fs::{self, File},
    io::Write,
    os::unix::fs::{DirBuilderExt, MetadataExt, OpenOptionsExt},
    path::{Path, PathBuf},
};
use summer_client::output::image_format;

pub const CHUNK: usize = 1024 * 1024;
const LIMIT: usize = 16 * 1024 * 1024;
pub struct Images {
    dir: Option<tempfile::TempDir>,
    current: Option<(File, PathBuf, usize, usize)>,
    pub paths: Vec<PathBuf>,
    total: usize,
    pub submitted: bool,
}
impl Images {
    pub fn new(home: &Path, id: &str) -> Result<Self> {
        ensure!(
            !id.is_empty()
                && id.len() <= 128
                && id
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_'),
            "invalid id"
        );
        let root = home.join("summer-input-images");
        let thread = root.join(id);
        for d in [&root, &thread] {
            match fs::DirBuilder::new().mode(0o700).create(d) {
                Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {}
                r => r?,
            }
            let m = d.symlink_metadata()?;
            ensure!(
                m.is_dir()
                    && m.mode() & 0o077 == 0
                    && m.uid() == rustix::process::getuid().as_raw(),
                "invalid image storage"
            );
        }
        Ok(Self {
            dir: Some(
                tempfile::Builder::new()
                    .prefix("turn-")
                    .tempdir_in(thread)?,
            ),
            current: None,
            paths: vec![],
            total: 0,
            submitted: false,
        })
    }
    pub fn append(&mut self, p: &Value) -> Result<Value> {
        let i = self.paths.len();
        let offset = p["offset"].as_u64().context("offset")? as usize;
        let size = p["size"].as_u64().context("size")? as usize;
        let s = p["chunk"].as_str().context("data")?;
        ensure!(
            !self.submitted
                && p.as_object().is_some_and(|o| o.len() == 5)
                && i < 8
                && p["index"] == i
                && size <= LIMIT
                && size > 0
                && offset < size
                && s.len() <= CHUNK,
            "invalid image"
        );
        let data = STANDARD.decode(s)?;
        ensure!(
            !data.is_empty() && data.len() <= size - offset,
            "invalid chunk"
        );
        if self.current.is_none() {
            ensure!(
                offset == 0 && self.total + size <= 2 * LIMIT,
                "invalid upload"
            );
            let ext = image_format(&data).context("not image")?;
            let path = self
                .dir
                .as_ref()
                .context("closed")?
                .path()
                .join(format!("{i}.{ext}"));
            let f = File::options()
                .create_new(true)
                .write(true)
                .mode(0o600)
                .open(&path)?;
            self.current = Some((f, path, size, 0));
        }
        let (file, path, expected, pos) = self.current.as_mut().context("no upload")?;
        ensure!(*pos == offset && size == *expected, "unexpected offset");
        file.write_all(&data)?;
        *pos += data.len();
        if *pos == size {
            self.paths.push(path.clone());
            self.total += size;
            self.current = None;
        }
        Ok(json!({"index":i,"offset":offset+data.len()}))
    }
    pub fn ready(&self, count: &Value) -> bool {
        !self.submitted
            && self.current.is_none()
            && !self.paths.is_empty()
            && count == self.paths.len()
    }
}
impl Drop for Images {
    fn drop(&mut self) {
        // A lost reply does not prove that Codex rejected a turn. Desktop history
        // still refers to these localImage paths.
        if self.submitted {
            if let Some(dir) = self.dir.take() {
                let _ = dir.into_path();
            }
        }
    }
}
