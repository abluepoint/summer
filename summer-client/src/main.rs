//! Summer desktop client. Sync and the optional compatibility adapters run independently.
mod local;
mod oauth;
mod remote;
mod sync;

use anyhow::{bail, ensure, Context, Result};
use clap::{Parser, Subcommand};
use notify::{RecursiveMode, Watcher};
use rustix::fs::{flock, FlockOperation};
use serde::Deserialize;
use std::{
    fs::{self, File},
    os::unix::{fs::MetadataExt, process::CommandExt},
    path::{Path, PathBuf},
    process::Command,
    sync::mpsc,
    time::{Duration, Instant},
};
use url::Url;

#[derive(Parser)]
#[command(version, about = "Summer 项目客户端")]
struct Args {
    #[command(subcommand)]
    command: Action,
}

#[derive(Subcommand)]
enum Action {
    /// 使用系统默认浏览器登录 Summer
    Login { config: PathBuf },
    /// 撤销当前项目的桌面授权，保留浏览器会话
    Logout { config: PathBuf },
    /// 检查当前项目登录状态，不输出凭据
    AuthStatus { config: PathBuf },
    /// Compare files without changing the repository or working tree
    Plan { config: PathBuf },
    /// Run one synchronization pass, including after an Agent turn
    Sync { config: PathBuf },
    /// Watch for changes and periodically reconcile missed events
    Watch { config: PathBuf },
    /// Show the local sync checkpoint without contacting the server
    Status { config: PathBuf },
    /// Print local platform and client version
    Device,
    /// Serve explicitly granted ProjectFiles operations (requires Python 3)
    Files { config: PathBuf },
    /// Initialize the project manifest for exactly one local grant
    Bind { config: PathBuf, project: String },
    /// Run an existing summer-connect bridge, forwarding its original arguments
    Agent {
        skill: PathBuf,
        #[arg(last = true)]
        args: Vec<String>,
    },
}

#[derive(Clone, Copy, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
enum Mode {
    Upload,
    Download,
    Both,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Config {
    server: String,
    #[serde(alias = "enterpriseId")]
    tenant_id: String,
    runtime_id: String,
    project_id: String,
    local_directory: PathBuf,
    repository_id: String,
    repository_directory: String,
    mode: Mode,
    token_file: Option<PathBuf>,
    #[serde(skip)]
    profile: PathBuf,
    #[serde(default)]
    session_cookie: bool,
    #[serde(default)]
    exclude: Vec<String>,
}

fn private(path: &Path) -> Result<String> {
    let meta = path.symlink_metadata()?;
    ensure!(
        meta.is_file()
            && meta.uid() == rustix::process::getuid().as_raw()
            && meta.mode() & 0o077 == 0
            && meta.len() <= 1024 * 1024,
        "配置和凭据必须为本人私有的普通文件"
    );
    Ok(fs::read_to_string(path)?)
}

impl Config {
    fn read(path: &Path) -> Result<Self> {
        let mut c: Self = serde_json::from_str(&private(path)?).context("配置格式不正确")?;
        let url = Url::parse(&c.server)?;
        ensure!(
            url.origin().ascii_serialization() == c.server
                && url.host().is_some()
                && (url.scheme() == "https"
                    || url.scheme() == "http"
                        && matches!(url.host_str(), Some("127.0.0.1" | "[::1]"))),
            "server 需要 HTTPS 源，HTTP 仅允许环回地址"
        );
        for id in [&c.tenant_id, &c.runtime_id, &c.project_id, &c.repository_id] {
            ensure!(
                !id.is_empty()
                    && id
                        .bytes()
                        .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_'),
                "无效的资源标识"
            );
        }
        ensure!(
            c.repository_directory.split('/').all(local::safe),
            "请选择专用存储库子目录"
        );
        let root = &c.local_directory;
        ensure!(
            root.is_absolute()
                && root.components().count() >= 3
                && root.canonicalize()? == *root
                && root.is_dir(),
            "本机目录必须是规范的绝对目录"
        );
        if let Some(home) = std::env::var_os("HOME") {
            let home = PathBuf::from(home);
            ensure!(
                !home.starts_with(root) && !root.starts_with(home.join(".codex")),
                "不允许同步用户主目录或 Codex 数据目录"
            );
        }
        c.profile = path.canonicalize()?;
        ensure!(!c.profile.starts_with(root), "配置和索引须存放于项目之外");
        if c.token_file.as_deref() == Some(Path::new("/path/to/private/access-token")) {
            c.token_file = None; // Placeholder exported by 1.1.31/32.
        }
        if let Some(token) = &c.token_file {
            ensure!(
                token.is_absolute() && !token.canonicalize()?.starts_with(root),
                "凭据须存放于项目之外"
            );
        } else {
            ensure!(!c.session_cookie, "测试会话需要显式指定 tokenFile");
        }
        Ok(c)
    }
}

fn main() -> Result<()> {
    use Action::*;
    let action = Args::parse().command;
    let mut py = Command::new("python3");
    py.arg("-I");
    const FILE_AGENT: &str =
        include_str!("../../summer-manage-server/src/main/resources/development/local_project.py");
    let path = match &action {
        Device => {
            println!(
                "summer-client {} {} {}",
                env!("CARGO_PKG_VERSION"),
                std::env::consts::OS,
                std::env::consts::ARCH
            );
            return Ok(());
        }
        Files { config } | Bind { config, .. } => {
            private(config)?;
            py.args(["-c", FILE_AGENT]);
            if let Bind { project, .. } = &action {
                py.arg("--bind").arg(config).arg(project);
            } else {
                py.arg("--connect").arg(config);
            }
            return Err(py.exec().into());
        }
        Agent { skill, args } => {
            let script = skill.join("scripts/rathole_bridge.py").canonicalize()?;
            // Keep sibling imports available to the original bridge, without PYTHONPATH.
            return Err(Command::new("python3")
                .arg("-E")
                .arg(script)
                .args(args)
                .exec()
                .into());
        }
        Login { config }
        | Logout { config }
        | AuthStatus { config }
        | Plan { config }
        | Sync { config }
        | Watch { config }
        | Status { config } => config,
    };
    let cfg = Config::read(path)?;
    let state = path.canonicalize()?.parent().unwrap().to_owned();
    let meta = state.metadata()?;
    ensure!(
        meta.mode() & 0o077 == 0 && meta.uid() == rustix::process::getuid().as_raw(),
        "配置目录权限须为 0700"
    );
    let status = matches!(action, Status { .. } | AuthStatus { .. });
    let _lock = if status {
        None
    } else {
        let file = File::open(&state)?;
        flock(&file, FlockOperation::NonBlockingLockExclusive)
            .context("该配置目录已有客户端在运行")?;
        Some(file)
    };
    match action {
        Login { .. } => return oauth::login(&cfg),
        Logout { .. } => return oauth::logout(&cfg),
        AuthStatus { .. } => return oauth::status(&cfg),
        _ => {}
    }
    let mut client = sync::Client::new(&cfg, &state)?;
    if status {
        return client.status();
    }
    if !matches!(action, Watch { .. }) {
        let conflicts = client.run(matches!(action, Plan { .. }), false)?;
        if conflicts != 0 {
            bail!("有 {conflicts} 个冲突，已保留双方内容");
        }
        return Ok(());
    }
    let (tx, rx) = mpsc::sync_channel(1);
    let mut watcher = notify::recommended_watcher(move |event: notify::Result<notify::Event>| {
        if !matches!(event,Ok(e) if e.kind.is_access()) {
            let _ = tx.try_send(());
        }
    })?;
    watcher.watch(&cfg.local_directory, RecursiveMode::Recursive)?;
    let mut next_full_scan = Instant::now();
    loop {
        let quick = Instant::now() < next_full_scan;
        match client.run(false, quick) {
            Err(err) if err.is::<oauth::LoginRequired>() => return Err(err),
            Err(err) => {
                eprintln!("同步暂停，30 秒后重试：{err:#}");
                std::thread::sleep(Duration::from_secs(30));
            }
            Ok(_) => {
                if !quick {
                    next_full_scan = Instant::now() + Duration::from_secs(300);
                }
                match rx.recv_timeout(next_full_scan.saturating_duration_since(Instant::now())) {
                    Ok(()) => {
                        std::thread::sleep(Duration::from_millis(1200));
                        while rx.try_recv().is_ok() {}
                    }
                    Err(mpsc::RecvTimeoutError::Timeout) => {}
                    Err(mpsc::RecvTimeoutError::Disconnected) => bail!("目录监听已停止"),
                }
            }
        }
    }
}
