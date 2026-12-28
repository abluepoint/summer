//! Summer desktop client. Project access and repository sync have independent grants.
mod manage;
mod network;
mod runtime;
use summer_client::{files, local, origin, private};
mod oauth;
mod remote;
mod sync;

use anyhow::{bail, ensure, Context, Result};
use clap::{Parser, Subcommand};
use notify::{RecursiveMode, Watcher};
use rustix::fs::{flock, FlockOperation};
use serde::Deserialize;
use std::{
    fs::File,
    os::unix::fs::MetadataExt,
    path::{Path, PathBuf},
    sync::mpsc,
    time::{Duration, Instant},
};

#[derive(Parser)]
#[command(version, about = "Summer 项目客户端")]
struct Args {
    #[command(subcommand)]
    command: Action,
}

#[derive(Subcommand)]
enum Action {
    /// 通过标准输入输出管理本机连接（版本化 JSON）
    Manage,
    /// 管理 Codex 运行时、TCP 桥接及 HTTPS 执行连接
    Runtime(runtime::Args),
    /// 管理 rathole 转发进程
    Network(network::Args),
    /// 按服务地址登录 Summer，无需项目配置
    Login(BrowserLogin),
    /// 在独立浏览器会话登录另一个账号，成功后替换原授权
    SwitchAccount(BrowserLogin),
    /// 撤销该服务的桌面登录，保留浏览器会话
    Logout {
        server: String,
        /// 仅撤销 0.2 版指定配置的旧授权
        #[arg(long)]
        legacy: bool,
    },
    /// 查看保存的桌面登录账号
    AuthStatus {
        server: String,
        #[arg(long)]
        json: bool,
        /// 在访问令牌即将过期时续期
        #[arg(long)]
        refresh: bool,
    },
    /// Compare files without changing the repository or working tree
    Plan { config: PathBuf },
    /// Run one synchronization pass
    Sync { config: PathBuf },
    /// Watch for changes and periodically reconcile missed events
    Watch { config: PathBuf },
    /// Show the local sync checkpoint without contacting the server
    Status { config: PathBuf },
    /// Print local platform and client version
    Device,
    /// 按项目授权提供本机文件访问
    Files { config: PathBuf },
    /// 创建或核对指定项目的本机绑定
    Bind { config: PathBuf, project: String },
}

#[derive(clap::Args)]
struct BrowserLogin {
    /// Summer 服务地址，也可传入原同步配置路径
    server: String,
    /// 输出一次性授权地址，手动在浏览器打开
    #[arg(long)]
    manual: bool,
    /// 单独请求连接自动配置授权
    #[arg(long)]
    connections: bool,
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

// A legacy command can still name a profile. Never reinterpret an external
// credential as a desktop login.
fn account_for(input: &str) -> Result<oauth::Account> {
    if !input.contains("://") {
        let cfg = Config::read(Path::new(input))?;
        ensure!(cfg.token_file.is_none(), "外部凭据由提供者管理");
        return oauth::Account::new(&cfg.server);
    }
    oauth::Account::new(&oauth::service(input)?)
}

impl Config {
    fn read(path: &Path) -> Result<Self> {
        let mut c: Self = serde_json::from_str(&private(path)?).context("配置格式不正确")?;
        c.server = origin(&c.server)?;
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
    let action = match Args::parse().command {
        Runtime(args) => return runtime::run(args),
        Network(args) => return network::run(args),
        other => other,
    };
    let path = match &action {
        Network(_) | Runtime(_) => unreachable!(),
        Manage => return manage::run(),
        Device => {
            println!(
                "summer-client {} {} {}",
                env!("CARGO_PKG_VERSION"),
                std::env::consts::OS,
                std::env::consts::ARCH
            );
            return Ok(());
        }
        Files { config } => {
            if config.extension().is_some_and(|ext| ext == "json") {
                ensure!(
                    !config.with_extension("disabled").exists(),
                    "项目文件代理已停用"
                );
                let st = crate::Status::new(config)?;
                return files::serve_with_status(config, || st.set("代理已启动"));
            }
            return files::serve(config);
        }
        Bind { config, project } => return files::bind(config, project),
        Login(options) | SwitchAccount(options) => {
            let account = account_for(&options.server)?;
            return oauth::login(
                &account,
                matches!(action, SwitchAccount(_)),
                options.manual,
                options.connections,
            );
        }
        Logout { server, legacy } => {
            let account = if *legacy {
                oauth::Account::legacy(&Config::read(Path::new(server))?)?
            } else {
                account_for(server)?
            };
            return oauth::logout(&account);
        }
        AuthStatus {
            server,
            json,
            refresh,
        } => {
            if !server.contains("://") && Config::read(Path::new(server))?.token_file.is_some() {
                ensure!(!json, "外部凭据由提供者管理");
                println!("使用外部凭据");
                return Ok(());
            }
            return oauth::status(&account_for(server)?, *json, *refresh);
        }
        Plan { config } | Sync { config } | Watch { config } | Status { config } => config,
    };
    synchronize(
        Config::read(path)?,
        matches!(action, Plan { .. }),
        matches!(action, Watch { .. }),
        matches!(action, Status { .. }),
    )
}

fn synchronize(cfg: Config, plan: bool, watch: bool, status: bool) -> Result<()> {
    let state = cfg.profile.parent().context("同步配置目录无效")?.to_owned();
    let meta = state.metadata()?;
    ensure!(
        meta.mode() & 0o077 == 0 && meta.uid() == rustix::process::getuid().as_raw(),
        "配置目录权限须为 0700"
    );

    let _lock = if status {
        None
    } else {
        let file = File::open(&state)?;
        flock(&file, FlockOperation::NonBlockingLockExclusive)
            .context("该配置目录已有客户端在运行")?;
        Some(file)
    };
    if let Some(expected) = std::env::var_os("SUMMER_CLIENT_ACCOUNT_SERVER") {
        ensure!(
            cfg.token_file.is_some() || expected == cfg.server.as_str(),
            "项目配置与当前登录的服务地址不一致，请更换配置或服务地址"
        );
    }
    let mut client = sync::Client::new(&cfg, &state)?;
    if status {
        return client.status();
    }
    if !watch {
        let conflicts = client.run(plan, false)?;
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

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Profile {
    name: String,
    args: Vec<String>,
    #[serde(rename = "runtimeMode")]
    runtime_mode: Option<String>,
    #[serde(rename = "localRules")]
    local_rules: Option<network::rules::LocalRules>,
}

#[derive(Clone)]
struct Status {
    project_files: Option<bool>,
    full_access: Option<bool>,
    path: PathBuf,
    _lock: std::sync::Arc<File>,
}
impl Status {
    fn new(profile: &Path) -> Result<Self> {
        let file = profile.with_extension("status");
        use std::os::unix::fs::OpenOptionsExt;
        ensure!(
            profile.extension().is_some_and(|ext| ext == "json"),
            "请选择 JSON 配置"
        );
        let lock = File::options()
            .read(true)
            .write(true)
            .create(true)
            .truncate(false)
            .mode(0o600)
            .custom_flags(libc::O_NOFOLLOW)
            .open(profile.with_extension("lock"))?;
        flock(&lock, FlockOperation::NonBlockingLockExclusive).context("该连接已启动")?;
        let status = Self {
            project_files: None,
            full_access: None,
            path: file,
            _lock: std::sync::Arc::new(lock),
        };
        status.set("正在连接")?;
        Ok(status)
    }
    fn set(&self, state: &str) -> Result<()> {
        self.publish(state, false)
    }
    fn publish(&self, state: &str, busy: bool) -> Result<()> {
        self.publish_status(state, busy, None)
    }
    fn publish_status(
        &self,
        state: &str,
        busy: bool,
        active_rules: Option<&[String]>,
    ) -> Result<()> {
        use std::io::Write;
        let mut tmp = tempfile::NamedTempFile::new_in(self.path.parent().context("配置目录无效")?)?;
        writeln!(
            tmp,
            "{}",
            serde_json::json!({"pid":std::process::id(),"state":state,"busy":busy,
                "projectFiles":self.project_files,"fullAccess":self.full_access,"activeRules":active_rules})
        )?;
        tmp.persist(&self.path)?;
        Ok(())
    }
}
