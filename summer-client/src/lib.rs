//! Shared, descriptor-relative file services for the client and server helper.
pub mod codex;
pub mod files;
pub mod input;
pub mod local;
pub mod output;
use anyhow::{ensure, Context, Result};
use std::{fs::File, os::unix::fs::MetadataExt, path::Path};
use url::Url;

pub fn private(path: &Path) -> Result<String> {
    use rustix::fs::{open, Mode as FileMode, OFlags};
    use std::io::Read;
    let file: File = open(
        path,
        OFlags::RDONLY | OFlags::NOFOLLOW | OFlags::NONBLOCK | OFlags::CLOEXEC,
        FileMode::empty(),
    )?
    .into();
    let meta = file.metadata()?;
    ensure!(
        meta.is_file()
            && meta.uid() == rustix::process::getuid().as_raw()
            && meta.mode() & 0o077 == 0
            && meta.len() <= 1024 * 1024,
        "配置和凭据必须为本人私有的普通文件"
    );
    let mut data = String::new();
    file.take(1024 * 1024 + 1).read_to_string(&mut data)?;
    ensure!(data.len() <= 1024 * 1024, "配置或凭据过大");
    Ok(data)
}

pub fn origin(raw: &str) -> Result<String> {
    let url = Url::parse(raw.trim()).context("请填写完整的 Summer 服务地址")?;
    ensure!(
        url.host().is_some()
            && url.username().is_empty()
            && url.password().is_none()
            && url.path() == "/"
            && url.query().is_none()
            && url.fragment().is_none()
            && (url.scheme() == "https"
                || url.scheme() == "http" && matches!(url.host_str(), Some("127.0.0.1" | "[::1]"))),
        "请填写 HTTPS 服务地址，不带路径、凭据或参数。HTTP 仅允许环回地址"
    );
    Ok(url.origin().ascii_serialization())
}
