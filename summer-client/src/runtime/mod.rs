mod agent;
mod deepseek_history;
mod desktop;
mod execution;
mod images;
mod policy;
mod projects;
mod rate_limits;
pub(crate) mod settings;
pub(crate) mod shared_port;
mod transfer;
mod transport;

use anyhow::{ensure, Context, Result};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{
    collections::{HashMap, HashSet},
    path::{Path, PathBuf},
    sync::mpsc::{self, SyncSender},
    thread,
    time::Duration,
};
use summer_client::{files, private};

#[derive(clap::Args)]
pub struct Args {
    #[command(subcommand)]
    action: Action,
}
#[derive(clap::Subcommand)]
enum Action {
    /// 接入 Agent，提供环回 TCP 桥接
    Bridge(Bridge),
    /// 保存运行时凭据
    Configure(settings::Configure),
    /// 验证 Codex，报到或建立 SSE 连接
    Report(settings::Report),
    /// 查看登记的运行时
    List {
        #[arg(long)]
        registry: Option<PathBuf>,
    },
    /// 从私有 JSON 启动配置运行
    Start { profile: PathBuf },
}
#[derive(clap::Args)]
struct Bridge {
    #[arg(long)]
    port: u16,
    #[arg(long)]
    runtime_config: PathBuf,
    #[arg(long, group = "auth")]
    direct: bool,
    #[arg(long, group = "auth")]
    key_file: Option<PathBuf>,
    #[arg(long, group = "auth")]
    report_url: Option<String>,
    #[command(flatten)]
    options: Options,
}
#[derive(
    Debug,
    Clone,
    Copy,
    Default,
    PartialEq,
    Eq,
    clap::ValueEnum,
    serde::Serialize,
    serde::Deserialize,
)]
pub(crate) enum Provider {
    #[default]
    #[serde(rename = "CODEX_APP_SERVER")]
    Codex,
    #[serde(rename = "CLAUDE_AGENT_SDK")]
    Claude,
    #[serde(rename = "DEEPSEEK_HARNESS")]
    Deepseek,
}

impl Provider {
    pub(crate) fn name(self) -> &'static str {
        match self {
            Self::Codex => "codex",
            Self::Claude => "claude",
            Self::Deepseek => "deepseek",
        }
    }

    pub(crate) fn executable(self, path: &Path) -> Result<PathBuf> {
        if self == Self::Codex {
            return resolve_codex(path);
        }
        use std::os::unix::fs::PermissionsExt;
        ensure!(path.is_absolute(), "请指定 Agent 可执行程序的绝对路径");
        let bin = path.canonicalize()?;
        ensure!(
            bin.is_file() && bin.metadata()?.permissions().mode() & 0o111 != 0,
            "Agent 程序不可执行"
        );
        Ok(bin)
    }
}

#[derive(clap::Args)]
pub(crate) struct Options {
    #[arg(long, value_enum, default_value = "codex")]
    pub provider: Provider,
    /// Claude Code 或 DeepSeek Harness 的可执行文件绝对路径
    #[arg(long, conflicts_with = "codex")]
    pub agent: Option<PathBuf>,
    #[arg(long, default_value = "codex")]
    pub codex: PathBuf,
    #[arg(long)]
    pub codex_home: Option<PathBuf>,
    #[arg(long = "execute-root")]
    pub roots: Vec<PathBuf>,
    /// 允许服务端请求无需逐次批准的完全访问，执行可超出项目目录
    #[arg(long)]
    pub allow_full_access: bool,
    /// 从本机 Codex 项目清单获取执行目录
    #[arg(long, conflicts_with_all = ["roots", "upload_after_turn"])]
    pub codex_projects: bool,
    /// 在已有执行目录内提供项目文件访问
    #[arg(long)]
    pub project_files: bool,
    /// 成功完成本机匹配目录的轮次后上传（仅 upload 模式）
    #[arg(long)]
    pub upload_after_turn: Option<PathBuf>,
    #[arg(long)]
    pub ca_file: Option<PathBuf>,
}
#[derive(Clone)]
struct Workspace {
    provider: Provider,
    executable: PathBuf,
    home: PathBuf,
    roots: Vec<PathBuf>,
    // Present only for automatically discovered projects.
    protected: Option<Vec<PathBuf>>,
    full: bool,
    project_files: bool,
    deepseek: deepseek_history::Index,
    threads: HashMap<String, PathBuf>,
    sampling: HashSet<String>,
    upload: Option<(PathBuf, SyncSender<()>)>,
}
pub(crate) fn resolve_codex(path: &Path) -> Result<PathBuf> {
    if path.is_absolute() {
        return Ok(path.canonicalize()?);
    }
    ensure!(path == Path::new("codex"), "请指定 Codex 绝对路径");
    std::env::split_paths(&std::env::var_os("PATH").unwrap_or_default())
        .filter(|d| d.is_absolute())
        .map(|d| d.join(path))
        .find(|p| p.is_file())
        .context("未找到 Codex")
}
impl Workspace {
    fn new(o: &Options) -> Result<Self> {
        Self::prepare(o, true)
    }
    fn prepare(o: &Options, launch: bool) -> Result<Self> {
        let home = std::env::var_os("HOME")
            .map(PathBuf::from)
            .context("HOME")?;
        let (bin, codex_home) = if o.provider == Provider::Codex {
            ensure!(o.agent.is_none(), "Codex 请使用 --codex");
            let dir = o
                .codex_home
                .clone()
                .unwrap_or_else(|| home.join(".codex"))
                .canonicalize()?;
            ensure!(dir.is_dir(), "请配置 Codex 主目录");
            (resolve_codex(&o.codex)?, dir)
        } else {
            ensure!(
                !o.codex_projects
                    && o.codex_home.is_none()
                    && !o.allow_full_access
                    && o.upload_after_turn.is_none(),
                "该运行时仅支持手动执行目录与请求批准"
            );
            let bin = o.provider.executable(
                o.agent
                    .as_deref()
                    .context("请使用 --agent 指定运行时程序")?,
            )?;
            (
                bin,
                home.join(if o.provider == Provider::Claude {
                    ".claude"
                } else {
                    ".dsh"
                }),
            )
        };
        ensure!(
            o.codex_projects || !o.roots.is_empty(),
            "请配置获准的工作区"
        );
        let mut roots = vec![];
        for p in &o.roots {
            let r = p.canonicalize()?;
            ensure!(
                p.is_absolute()
                    && r.components().count() >= 3
                    && r.is_dir()
                    && !home.starts_with(&r)
                    && !r.starts_with(&codex_home)
                    && !codex_home.starts_with(&r)
                    && !r.starts_with(home.join(".codex"))
                    && (o.provider == Provider::Codex
                        || (!bin.starts_with(&r)
                            && !r
                                .starts_with(home.join("Library/Application Support/abluepoint")))),
                "工作区无效"
            );
            if o.project_files {
                ensure!(
                    p.as_os_str() == r.as_os_str()
                        && !r
                            .iter()
                            .any(|part| part.as_encoded_bytes().starts_with(b".")),
                    "文件访问仅支持真实且非隐藏的执行目录"
                );
            }
            roots.push(r)
        }
        let mut ws = Self {
            provider: o.provider,
            executable: bin,
            home: codex_home,
            roots,
            protected: o.codex_projects.then(|| {
                vec![
                    home.join(".codex"),
                    home.join("Library/Application Support/abluepoint"),
                ]
            }),
            full: o.allow_full_access,
            project_files: o.project_files,
            deepseek: Default::default(),
            threads: HashMap::new(),
            sampling: HashSet::new(),
            upload: None,
        };
        if let Some(path) = &o.upload_after_turn {
            let digest = Sha256::digest(private(path)?.as_bytes());
            let config = crate::Config::read(path)?;
            ensure!(
                config.mode == crate::Mode::Upload
                    && ws.permits(&config.local_directory)
                    && !ws.roots.iter().any(|r| config.profile.starts_with(r)),
                "归档仅允许独立的上传配置"
            );
            if !launch {
                return Ok(ws);
            }
            let (tx, rx) = mpsc::sync_channel(1);
            ws.upload = Some((config.local_directory, tx));
            let path = config.profile;
            thread::spawn(move || {
                while rx.recv().is_ok() {
                    let result = (|| -> Result<()> {
                        let cfg = crate::Config::read(&path)?;
                        ensure!(
                            cfg.mode == crate::Mode::Upload
                                && Sha256::digest(private(&path)?.as_bytes()) == digest,
                            "配置已变更"
                        );
                        crate::synchronize(cfg, false, false, false)
                    })();
                    if result.is_err() {
                        eprintln!("执行后上传未完成，请检查同步配置")
                    }
                }
            });
        }
        Ok(ws)
    }
    fn project_root(&self, value: &Value) -> Option<PathBuf> {
        let Some(protected) = &self.protected else {
            return self.path(value);
        };
        let p = PathBuf::from(value.as_str()?);
        (p.is_absolute()
            && p.components().count() >= 3
            && p.is_dir()
            && !p
                .iter()
                .any(|part| part.as_encoded_bytes().starts_with(b"."))
            && protected
                .iter()
                .chain([&self.home])
                .all(|s| !s.starts_with(&p) && !p.starts_with(s))
            && p.canonicalize()
                .is_ok_and(|real| real.as_os_str() == p.as_os_str()))
        .then_some(p)
    }

    fn discover(&self) -> Result<(usize, Vec<PathBuf>)> {
        let until = std::time::Instant::now() + Duration::from_secs(5);
        let mut rpc = summer_client::codex::Connection::open(
            &self.executable,
            &self.home,
            &self.home,
            "summer_development",
            until,
        )
        .context("Codex App Server 初始化失败")?;
        let mut params = json!({"limit":100});
        let mut roots = Vec::new();
        let mut projects = 0;
        let mut seen = HashSet::new();
        loop {
            let page = rpc
                .call("project/list", params.clone(), until)
                .context("Codex 项目查询失败")?;
            let result = &page["result"];
            for project in result["data"]
                .as_array()
                .context("无法读取 Codex 项目清单")?
            {
                let mut valid = false;
                for root in project["roots"].as_array().context("项目目录无效")? {
                    if let Some(path) = self.project_root(&root["path"]) {
                        valid = true;
                        if !roots.contains(&path) {
                            roots.push(path);
                        }
                    }
                }
                projects += usize::from(valid);
            }
            let Some(next) = result["nextCursor"].as_str().filter(|s| !s.is_empty()) else {
                break;
            };
            ensure!(seen.insert(next.to_owned()), "Codex 项目分页异常");
            params["cursor"] = json!(next);
        }
        Ok((projects, roots))
    }

    fn cwd(&self) -> &Path {
        self.roots
            .iter()
            .find(|root| self.permits(root))
            .unwrap_or(&self.home)
    }
    fn permits(&self, p: &Path) -> bool {
        self.roots.iter().any(|r| p.starts_with(r))
            && p.is_dir()
            && p.canonicalize()
                .is_ok_and(|real| real.as_os_str() == p.as_os_str())
    }
    fn path(&self, v: &Value) -> Option<PathBuf> {
        let p = PathBuf::from(v.as_str()?);
        self.permits(&p).then_some(p)
    }
    fn admit(&mut self, row: &Value) -> Option<String> {
        let id = row["id"].as_str()?.to_owned();
        let root = self.path(&row["cwd"])?;
        self.threads.insert(id.clone(), root);
        Some(id)
    }
    fn schedule(&self, thread: &Value) {
        if let Some((root, tx)) = &self.upload {
            if thread.as_str().and_then(|id| self.threads.get(id)) == Some(root) {
                let _ = tx.try_send(());
            }
        }
    }
}

pub fn run(args: Args) -> Result<()> {
    use clap::Parser;
    let mut action = args.action;
    let mut status = None;
    if let Action::Start { profile } = action {
        let p: crate::Profile = serde_json::from_str(&private(&profile)?)?;
        let args = crate::Args::try_parse_from(
            ["summer-client", "runtime"]
                .into_iter()
                .chain(p.args.iter().map(String::as_str)),
        )?;
        let crate::Action::Runtime(parsed) = args.command else {
            anyhow::bail!("配置类型无效")
        };
        ensure!(
            matches!(parsed.action, Action::Bridge(_) | Action::Report(_)),
            "请选择 bridge 或 report"
        );
        status = Some(crate::Status::new(&profile)?);
        action = parsed.action;
    }
    match action {
        Action::Bridge(b) => {
            ensure!(
                b.port > 0 && (b.direct || b.key_file.is_some() || b.report_url.is_some()),
                "需要端口和认证方式"
            );
            let mut ws = Workspace::new(&b.options)?;
            if let Some(protected) = &mut ws.protected {
                for file in [Some(&b.runtime_config), b.key_file.as_ref()]
                    .into_iter()
                    .flatten()
                {
                    protected.push(file.canonicalize()?);
                }
                ws.roots = ws.discover()?.1;
            }
            if ws.project_files || ws.provider != Provider::Codex {
                for file in [Some(&b.runtime_config), b.key_file.as_ref()]
                    .into_iter()
                    .flatten()
                {
                    let private = file.canonicalize()?;
                    ensure!(
                        !ws.roots.iter().any(|r| private.starts_with(r)),
                        "文件目录不能包含运行时凭据"
                    );
                }
            }
            let token = files::credential(&b.runtime_config)?;
            let key = if let Some(path) = &b.key_file {
                let key = private(path)?.trim().to_string();
                ensure!(
                    key.len() == 64
                        && key
                            .bytes()
                            .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase()),
                    "密钥无效"
                );
                key
            } else {
                format!("{:x}", Sha256::digest(token.as_bytes()))
            };
            let listener = if b.direct {
                shared_port::Listener::join(b.port, &key)?
            } else {
                shared_port::Listener::Exclusive(std::net::TcpListener::bind((
                    "127.0.0.1",
                    b.port,
                ))?)
            };
            if let Some(url) = b.report_url {
                settings::endpoint(&url, "app-server-forward")?;
                let http = files::http(b.options.ca_file.as_deref(), Duration::from_secs(8))?;
                let auth = format!("Bearer {token}");
                thread::spawn(move || loop {
                    let response = http.put(&url).set("Authorization", &auth).send_json(
                        json!({"appServerAddress":format!("tcp://127.0.0.1:{}",b.port)}),
                    );
                    if matches!(response,Ok(ref r) if r.status()==200) {
                        break;
                    }
                    if matches!(response, Err(ureq::Error::Status(401 | 403, _))) {
                        eprintln!("转发上报凭据已拒绝");
                        break;
                    }
                    thread::sleep(Duration::from_secs(5))
                });
            }
            if let Some(st) = &mut status {
                st.project_files = Some(ws.project_files);
                st.full_access = Some(ws.full);
                st.set("等待连接")?;
            }
            transport::bridge(listener, ws, &key, &token, status.as_ref())
        }
        Action::Report(r) => settings::report(r, status.as_ref()),
        Action::Configure(c) => settings::configure(c),
        Action::List { registry } => settings::list(registry),
        Action::Start { .. } => unreachable!(),
    }
}

pub(crate) struct Launch {
    pub options: Options,
    pub credential: PathBuf,
    pub port: u16,
}
impl Launch {
    pub fn projects(&self) -> Result<(usize, Vec<PathBuf>)> {
        let mut ws = Workspace::prepare(&self.options, false)?;
        if let Some(protected) = &mut ws.protected {
            protected.push(self.credential.clone());
        }
        if ws.provider != Provider::Codex {
            return Ok((ws.roots.len(), ws.roots));
        }
        ws.discover()
    }
}
/// Desktop connections always terminate at a loopback TCP bridge.
pub(crate) fn profile(args: &[String], validate: bool) -> Result<Launch> {
    use clap::Parser;
    let parsed = crate::Args::try_parse_from(
        ["summer-client", "runtime"]
            .into_iter()
            .chain(args.iter().map(String::as_str)),
    )
    .map_err(|_| anyhow::anyhow!("无法识别运行时配置"))?;
    let crate::Action::Runtime(Args {
        action: Action::Bridge(b),
    }) = parsed.command
    else {
        anyhow::bail!("桌面仅支持 TCP 运行时")
    };
    ensure!(
        b.direct && b.options.ca_file.is_none(),
        "请使用 TCP 运行时配置"
    );
    if validate {
        Workspace::prepare(&b.options, false)?;
    }
    Ok(Launch {
        options: b.options,
        credential: b.runtime_config,
        port: b.port,
    })
}
