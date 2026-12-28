use super::{resolve_codex, transport, Options, Workspace};
use crate::Status;
use anyhow::{ensure, Context, Result};
use rustix::fs::{flock, FlockOperation};
use serde_json::{json, Value};
use std::{
    fs::{self, File},
    io::Write,
    os::unix::fs::{DirBuilderExt, MetadataExt, OpenOptionsExt},
    path::{Path, PathBuf},
    thread,
    time::{Duration, Instant},
};
use summer_client::{codex, files, private};
use url::Url;

#[derive(clap::Args)]
struct Target {
    #[arg(long,conflicts_with_all=["env","registry"])]
    config: Option<PathBuf>,
    #[arg(long)]
    env: Option<String>,
    #[arg(long)]
    registry: Option<PathBuf>,
}
#[derive(clap::Args)]
pub struct Configure {
    #[command(flatten)]
    target: Target,
    address: Option<String>,
    #[arg(long)]
    workspace: Option<PathBuf>,
    #[arg(long)]
    replace: bool,
}
#[derive(clap::Args)]
pub struct Report {
    #[command(flatten)]
    target: Target,
    #[command(flatten)]
    options: Options,
    #[arg(long)]
    watch: bool,
    #[arg(long, requires = "watch")]
    sse: bool,
}
pub fn endpoint(s: &str, operation: &str) -> Result<()> {
    let url = Url::parse(s)?;
    ensure!(
        url.host().is_some()
            && url.username().is_empty()
            && url.password().is_none()
            && url.query().is_none()
            && url.fragment().is_none()
            && (url.scheme() == "https"
                || url.scheme() == "http"
                    && matches!(url.host_str(), Some("127.0.0.1" | "[::1]" | "localhost"))),
        "接入地址须使用 HTTPS 或环回 HTTP"
    );
    let id = url
        .path()
        .strip_prefix("/api/v1/public/runtime-connections/")
        .and_then(|p| p.strip_suffix(&format!("/{operation}")))
        .context("运行时接入地址无效")?;
    ensure!(files::uuid(id)? == id, "运行时 ID 无效");
    Ok(())
}
fn registry(p: Option<PathBuf>) -> Result<(PathBuf, Value)> {
    let path = p.unwrap_or(
        PathBuf::from(std::env::var_os("HOME").context("HOME")?)
            .join("Library/Application Support/abluepoint/summer-dev/runtime-environments.json"),
    );
    let v: Value = serde_json::from_str(&private(&path)?)?;
    ensure!(
        v["environments"]
            .get(v["default"].as_str().context("缺少默认环境")?)
            .is_some(),
        "环境配置无效"
    );
    Ok((
        path.canonicalize()?
            .parent()
            .context("registry")?
            .to_owned(),
        v,
    ))
}
pub fn list(p: Option<PathBuf>) -> Result<()> {
    let (dir, v) = registry(p)?;
    for (name, row) in v["environments"].as_object().context("环境配置无效")? {
        let path = dir.join(row["config"].as_str().context("环境配置无效")?);
        println!(
            "{} {} {}",
            name,
            if name == &v["default"] {
                "（默认）"
            } else {
                ""
            },
            if path.is_file() {
                "已配置"
            } else {
                "待配置"
            }
        )
    }
    Ok(())
}
impl Target {
    fn resolve(self) -> Result<(PathBuf, Option<String>)> {
        if let Some(path) = self.config {
            return Ok((path, None));
        }
        let (dir, v) = registry(self.registry)?;
        let key = self
            .env
            .as_deref()
            .or_else(|| v["default"].as_str())
            .context("请选择环境")?;
        let item = &v["environments"][key];
        let path = dir.join(item["config"].as_str().context("未登记环境")?);
        Ok((
            path,
            Some(item["url"].as_str().context("接入地址无效")?.to_owned()),
        ))
    }
}

fn directory(path: &Path) -> Result<&Path> {
    let parent = path.parent().context("目录无效")?;
    let meta = parent.symlink_metadata()?;
    ensure!(
        meta.is_dir()
            && meta.uid() == rustix::process::getuid().as_raw()
            && meta.mode() & 0o077 == 0,
        "配置目录须为本人私有目录"
    );
    Ok(parent)
}

pub fn configure(args: Configure) -> Result<()> {
    let (path, registered) = args.target.resolve()?;
    let addr = args
        .address
        .or(registered.clone())
        .context("请提供接入地址")?;
    endpoint(&addr, "check-in")?;
    ensure!(registered.is_none_or(|s| s == addr), "地址与登记不一致");
    fs::DirBuilder::new()
        .recursive(true)
        .mode(0o700)
        .create(path.parent().context("配置路径")?)?;
    let dir = directory(&path)?;
    let mut value = if args.replace {
        let old: Value = serde_json::from_str(&private(&path)?)?;
        ensure!(old["url"] == addr, "不能更改凭据所属的运行时");
        old
    } else {
        ensure!(!path.exists(), "配置已存在");
        json!({"url":addr,"interval":30})
    };
    if let Some(folder) = args.workspace {
        ensure!(folder.is_absolute() && folder.is_dir(), "工作目录无效");
        value["defaultFilePath"] = json!(folder.canonicalize()?);
    }
    use rustix::termios::{tcgetattr, tcsetattr, LocalModes, OptionalActions};
    let input = std::io::stdin();
    let old = tcgetattr(&input).context("请使用交互终端")?;
    let mut mode = old.clone();
    mode.local_modes.remove(LocalModes::ECHO);
    eprint!("Summer 接入凭据（隐藏输入） ");
    tcsetattr(&input, OptionalActions::Now, &mode)?;
    let mut token = String::new();
    let read = input.read_line(&mut token);
    tcsetattr(&input, OptionalActions::Now, &old)?;
    eprintln!();
    read?;
    value["token"] = json!(token.trim());
    let mut tmp = tempfile::NamedTempFile::new_in(dir)?;
    writeln!(tmp, "{value}")?;
    tmp.as_file().sync_all()?;
    files::credential(tmp.path())?;
    if args.replace {
        tmp.persist(path)?;
    } else {
        tmp.persist_noclobber(path)?;
    }
    Ok(())
}

pub fn report(r: Report, status: Option<&Status>) -> Result<()> {
    ensure!(
        r.options.provider == super::Provider::Codex && r.options.agent.is_none(),
        "该运行时请使用 TCP 桥接"
    );
    ensure!(!r.options.codex_projects, "自动项目仅用于 TCP 运行时");
    let (path, reg) = r.target.resolve()?;
    let dir = directory(&path)?;
    let settings: Value = serde_json::from_str(&private(&path)?)?;
    let url = settings["url"].as_str().context("缺少接入地址")?.to_owned();
    endpoint(&url, "check-in")?;
    ensure!(reg.is_none_or(|s| s == url), "环境和接入地址不一致");
    let auth = format!("Bearer {}", files::credential(&path)?);
    let poll = settings["interval"].as_u64().unwrap_or(30);
    ensure!(poll > 0, "报到周期无效");
    let lock = File::options()
        .create(true)
        .truncate(false)
        .read(true)
        .write(true)
        .mode(0o600)
        .custom_flags(libc::O_NOFOLLOW)
        .open(dir.join(".reporter.lock"))?;
    flock(&lock, FlockOperation::NonBlockingLockExclusive)?;
    let http = files::http(r.options.ca_file.as_deref(), Duration::from_secs(10))?;
    let workspace = settings["defaultFilePath"].as_str().map(PathBuf::from);
    let probe = dir.join("app-server-home");
    fs::DirBuilder::new()
        .recursive(true)
        .mode(0o700)
        .create(&probe)?;
    directory(&probe.join("probe"))?;
    let mut rpc = codex::Connection::open(
        &resolve_codex(&r.options.codex)?,
        &probe,
        workspace.as_deref().unwrap_or(&probe),
        "summer-local-check-in",
        Instant::now() + Duration::from_secs(10),
    )?;
    let mut started = false;
    let mut failures = 0;
    loop {
        let reply = rpc.call(
            "config/read",
            json!({"includeLayers":false}),
            Instant::now() + Duration::from_secs(10),
        )?;
        ensure!(reply["result"].is_object(), "Codex 探测失败");
        let request = http.post(&url).set("Authorization", &auth);
        let response = match &workspace {
            Some(w) => request.send_json(json!({"localDirectory":w})),
            None => request.send_bytes(&[]),
        };
        match response {
            Ok(v) if v.status() == 204 => {
                failures = 0;
                if !started && r.sse {
                    ensure!(url.starts_with("https://"), "SSE 须使用 HTTPS");
                    let scope = Workspace::new(&r.options)?;
                    let base = url.trim_end_matches("/check-in").to_owned();
                    let stream = files::http(r.options.ca_file.as_deref(), Duration::ZERO)?;
                    let http = http.clone();
                    let auth = auth.clone();
                    let st = status.cloned();
                    thread::spawn(move || {
                        if transport::sse(scope, &base, &auth, &http, &stream, st.as_ref()).is_err()
                        {
                            std::process::exit(1)
                        }
                    });
                } else if !r.sse {
                    if let Some(st) = status {
                        st.set("已报到")?
                    }
                }
                if !started {
                    println!("Codex 已验证，Summer 报到 HTTP 204");
                }
                started = true;
            }
            Err(ureq::Error::Status(400..=499, _)) => anyhow::bail!("运行时拒绝报到"),
            _ => {
                failures += 1;
                ensure!(r.watch && failures < 3, "报到失败");
            }
        }
        if !r.watch {
            return Ok(());
        }
        thread::sleep(Duration::from_secs(if failures == 0 {
            poll
        } else {
            poll.min(5)
        }));
    }
}
