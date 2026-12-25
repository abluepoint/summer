//! Summer management endpoint. The rathole process owns the data path.
pub(crate) mod p2p;
pub(crate) mod peer;
pub(crate) mod rules;
use anyhow::{ensure, Context, Result};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{
    fs,
    io::{Read, Write},
    net::{TcpListener, TcpStream},
    path::PathBuf,
    process::{Child, Command, Stdio},
    sync::atomic::{AtomicBool, Ordering},
    thread,
    time::{Duration, Instant},
};
use subtle::ConstantTimeEq;
use summer_client::{files, private};
use url::Url;

static STOP: AtomicBool = AtomicBool::new(false);

#[derive(clap::Args)]
#[command(group(clap::ArgGroup::new("mode_source").required(true).args(["manage_listen","summer","profile","peer_file","visitor_file"])))]
pub struct Args {
    /// 使用本机私有网络连接配置
    #[arg(long)]
    pub profile: Option<PathBuf>,
    /// 本机主动配对的私有配置，使用服务端审批和本机转发目标
    #[arg(long, conflicts_with_all = ["mode","password_file","token_file","cache","allow_docker_host_http"])]
    pub peer_file: Option<PathBuf>,
    /// P2P 访问端私有配置，连接已批准规则的 TCP 入口
    #[arg(long, conflicts_with_all = ["mode","password_file","token_file","cache","allow_docker_host_http"])]
    pub visitor_file: Option<PathBuf>,
    #[arg(long)]
    pub manage_listen: Option<std::net::SocketAddrV4>,
    #[arg(long)]
    pub summer: Option<String>,
    #[arg(long)]
    pub allow_docker_host_http: bool,
    #[arg(long,value_parser=["server","client"])]
    pub mode: Option<String>,
    #[arg(long,conflicts_with_all=["password_file","mode"])]
    pub token_file: Option<PathBuf>,
    #[arg(long, requires = "mode")]
    pub password_file: Option<PathBuf>,
    #[arg(long, default_value = "rathole")]
    pub rathole: PathBuf,
    /// 本机私有配置缓存。未指定时由管理端重新下发。
    #[arg(long)]
    pub cache: Option<PathBuf>,
}
fn credentials(args: &Args) -> Result<(String, String)> {
    let password = std::env::var("RATHOLE_MANAGEMENT_PASSWORD").ok();
    if let Some(path) = &args.token_file {
        ensure!(password.is_none(), "重复的管理凭据");
        let token = private(path)?.trim().to_string();
        let mode = token_role(&token)?;
        return Ok((mode.into(), token));
    }
    let role = args.mode.as_ref().context("需要 --mode")?;
    ensure!(args.manage_listen.is_some(), "部署令牌缺失");
    let pass = if let Some(file) = &args.password_file {
        ensure!(password.is_none(), "重复的管理凭据");
        private(file)?.trim_end_matches(['\r', '\n']).to_string()
    } else {
        password.context("需要管理密码文件或环境变量")?
    };
    validate_password(&pass)?;
    let digest = Sha256::digest(format!("summer-rathole-management-password:{role}:{pass}"));
    Ok((role.clone(), format!("{}_{:x}", &role[..1], digest)))
}
struct Manager {
    role: String,
    binary: PathBuf,
    directory: tempfile::TempDir,
    cache: Option<PathBuf>,
    revision: u64,
    desired: Value,
    local_rules: Option<rules::LocalRules>,
    peer_rules: Vec<peer::Rule>,
    blocked: Vec<String>,
    state_dir: Option<PathBuf>,
    visitor: bool,
    child: Option<Child>,
    next_retry: Instant,
}
pub(crate) fn state_name(state: &str) -> &'static str {
    match state {
        "DISABLED" => "已停用",
        "PENDING" => "等待审批",
        "REJECTED" => "已拒绝",
        "REVOKED" => "已撤销",
        "DELETED" => "配对已删除",
        "EXPIRED" => "申请已过期",
        "NO_RULE" => "等待转发规则",
        "READY" => "等待恢复",
        "WAITING" | "" => "等待配置",
        _ => "未知状态",
    }
}
impl Manager {
    fn state(&self) -> &'static str {
        if !self.blocked.is_empty() {
            "P2P 配对文件异常"
        } else if self.child.is_some() {
            "转发运行中"
        } else if self.local_rules.is_some() && self.desired["state"] == "READY" {
            "等待匹配规则"
        } else {
            state_name(self.desired["state"].as_str().unwrap_or_default())
        }
    }

    fn stop(&mut self) {
        self.blocked.clear();
        if let Some(mut child) = self.child.take() {
            let _ = child.kill();
            let _ = child.wait();
        }
        let _ = fs::remove_file(self.directory.path().join("rathole.toml"));
    }
    fn valid(&self, d: &Value) -> bool {
        valid_desired(d, &self.role)
    }
    fn apply(&mut self, revision: u64, d: Value) -> Result<()> {
        ensure!(self.valid(&d), "转发配置无效");
        if let Some(path) = &self.cache {
            if self.desired != d || self.revision != revision {
                let mut f = tempfile::NamedTempFile::new_in(path.parent().context("缓存路径")?)?;
                serde_json::to_writer(&mut f, &json!({"revision":revision,"desired":d}))?;
                f.as_file().sync_all()?;
                f.persist(path)?;
            }
        }
        if d["state"] != "READY" || self.desired["toml"] != d["toml"] {
            self.stop()
        }
        self.revision = revision;
        self.desired = d;
        self.start()
    }
    fn start(&mut self) -> Result<()> {
        if self.child.is_some() || self.desired["state"] != "READY" {
            return Ok(());
        }
        self.next_retry = Instant::now() + Duration::from_secs(3);
        // Keep revision checks and offline cache tied to the original signed-in
        // management source. Apply desktop choices only to the engine input.
        let source = self.desired["toml"].as_str().context("无配置")?;
        let resolved;
        let text = if let Some(rules) = &self.local_rules {
            let Some(config) = rules.resolve(source)? else {
                return Ok(());
            };
            resolved = config;
            resolved.as_str()
        } else {
            source
        };
        let rules = self
            .local_rules
            .as_ref()
            .map_or(&self.peer_rules, |group| &group.rules);
        let protected;
        let provider = rules.iter().any(|rule| rule.p2p.is_some());
        self.blocked.clear();
        let text = if provider {
            let Some(config) = p2p::protect(text, rules, &mut self.blocked)? else {
                return Ok(());
            };
            protected = config;
            protected.as_str()
        } else {
            text
        };
        let file = self.directory.path().join("rathole.toml");
        let mut tmp = tempfile::NamedTempFile::new_in(self.directory.path())?;
        tmp.write_all(text.as_bytes())?;
        tmp.persist(&file)?;
        let mut engine = Command::new(&self.binary);
        engine
            .arg(format!("--{}", self.role))
            .env_remove("RATHOLE_P2P_STATUS");
        if provider || self.visitor {
            engine
                .arg("--state-dir")
                .arg(self.state_dir.as_ref().context("P2P 需要持久身份目录")?);
        }
        if self.visitor {
            let route = self.directory.path().join("route");
            let _ = fs::remove_file(&route);
            engine.env("RATHOLE_P2P_STATUS", route);
        }
        self.child = Some(
            engine
                .arg(file)
                .env_remove("RATHOLE_MANAGEMENT_PASSWORD")
                .stdin(Stdio::null())
                .spawn()?,
        );
        Ok(())
    }
    fn tick(&mut self) -> Result<()> {
        if let Some(child) = self.child.as_mut() {
            if child.try_wait()?.is_some() {
                self.child = None;
                self.next_retry = Instant::now() + Duration::from_secs(2);
            }
        }
        if Instant::now() >= self.next_retry && self.start().is_err() {
            eprintln!("转发启动失败，将重试")
        }
        Ok(())
    }
    fn receive(&mut self, conn: &mut TcpStream, auth: &str) -> Result<u16> {
        let mut data = Vec::new();
        let mut buf = [0; 4096];
        let (pos, size) = loop {
            let mut fields = [httparse::EMPTY_HEADER; 48];
            let mut req = httparse::Request::new(&mut fields);
            if let httparse::Status::Complete(n) = req.parse(&data)? {
                if req.method != Some("PUT") || req.path != Some("/v1/config") {
                    return Ok(404);
                }
                let header = |k: &str| {
                    req.headers
                        .iter()
                        .find(|f| f.name.eq_ignore_ascii_case(k))
                        .map(|f| f.value)
                        .unwrap_or_default()
                };
                if !bool::from(header("Authorization").ct_eq(auth.as_bytes())) {
                    return Ok(401);
                }
                if !header("Content-Type").starts_with(b"application/json") {
                    return Ok(415);
                }
                let size = std::str::from_utf8(header("Content-Length"))?.parse::<usize>()?;
                if !(1..=2 * 1024 * 1024).contains(&size) {
                    return Ok(413);
                }
                break (n, size);
            }
            ensure!(data.len() < 16384, "请求头过长");
            let len = conn.read(&mut buf)?;
            ensure!(len > 0, "EOF");
            data.extend_from_slice(&buf[..len]);
        };
        let received = data.len();
        ensure!(received <= pos + size, "额外内容");
        data.resize(pos + size, 0);
        conn.read_exact(&mut data[received..])?;
        let mut d: Value = serde_json::from_slice(&data[pos..])?;
        ensure!(self.valid(&d), "配置无效");
        let revision = d
            .as_object_mut()
            .context("无配置")?
            .remove("revision")
            .and_then(|x| x.as_u64())
            .filter(|v| *v > 0)
            .context("无版本")?;
        if revision < self.revision || revision == self.revision && self.desired != d {
            return Ok(409);
        }
        Ok(if self.apply(revision, d).is_ok() {
            204
        } else {
            503
        })
    }
}
impl Drop for Manager {
    fn drop(&mut self) {
        self.stop();
    }
}

pub fn run(mut args: Args) -> Result<()> {
    use clap::Parser;
    let mut status = None;
    let mut state_dir = args.profile.as_ref().map(|p| p.with_extension("p2p"));
    let mut local_rules = None;
    if let Some(path) = args.profile.take() {
        let profile: crate::Profile = serde_json::from_str(&private(&path)?)?;
        let parsed = crate::Args::try_parse_from(
            ["summer-client", "network"]
                .into_iter()
                .chain(profile.args.iter().map(String::as_str)),
        )?;
        let crate::Action::Network(config) = parsed.command else {
            anyhow::bail!("配置类型错误")
        };
        ensure!(config.profile.is_none(), "网络配置不可嵌套");
        local_rules = profile.local_rules;
        if let Some(rules) = &local_rules {
            ensure!(
                config.mode.as_deref() == Some("client") && config.manage_listen.is_some(),
                "本机规则只适用于下发型客户端"
            );
            peer::Rule::validate_all(&rules.rules)?;
        }
        status = Some(crate::Status::new(&path)?);
        args = config;
    }
    if args.rathole == std::path::Path::new("rathole") {
        let bundled = std::env::current_exe()?.with_file_name("rathole");
        if bundled.is_file() {
            args.rathole = bundled;
        } else if bundled.ends_with("Contents/MacOS/rathole") {
            anyhow::bail!("应用内缺少 rathole，请重新安装完整的 Summer Client");
        }
    }
    if state_dir.is_none() {
        state_dir = args
            .peer_file
            .as_ref()
            .or(args.visitor_file.as_ref())
            .map(|p| p.with_extension("p2p"));
    }
    let (role, token) = if args.peer_file.is_some() || args.visitor_file.is_some() {
        ("client".into(), String::new())
    } else {
        credentials(&args)?
    };
    let auth = format!("Bearer {token}");
    let listener = args.manage_listen.map(TcpListener::bind).transpose()?;
    // Signal handlers perform only an atomic store. Child teardown runs here.
    for signal in [libc::SIGTERM, libc::SIGINT] {
        unsafe {
            signal_hook_registry::register(signal, || STOP.store(true, Ordering::Relaxed))?;
        }
    }
    let mut manager = Manager {
        role,
        binary: args.rathole,
        directory: tempfile::Builder::new()
            .prefix("summer-rathole-")
            .tempdir()?,
        cache: args.cache,
        revision: 0,
        desired: Value::Null,
        local_rules,
        peer_rules: Vec::new(),
        blocked: Vec::new(),
        state_dir,
        visitor: args.visitor_file.is_some(),
        child: None,
        next_retry: Instant::now(),
    };
    if let Some(path) = &args.visitor_file {
        return p2p::Visitor::read(path)?.run(&mut manager, status.as_ref());
    }
    if let Some(path) = &args.peer_file {
        let profile = peer::Profile::read(path)?;
        manager.peer_rules = profile.peer.rules.clone();
        return profile.run(&mut manager, status.as_ref());
    }
    if let Some(path) = &manager.cache {
        if path.exists() {
            let cached: Value = serde_json::from_str(&private(path)?)?;
            let revision = cached["revision"].as_u64().unwrap_or(1);
            let desired = cached.get("desired").cloned().unwrap_or(cached);
            ensure!(manager.valid(&desired), "缓存配置无效");
            manager.desired = desired;
            manager.revision = revision;
            manager.start()?;
        }
    }
    if let Some(server) = listener {
        server.set_nonblocking(true)?;
        let mut previous = None;
        while !STOP.load(Ordering::Relaxed) {
            manager.tick()?;
            let state = manager.state();
            if previous != Some(state) {
                if let Some(st) = &status {
                    st.set(state)?;
                }
                previous = Some(state);
            }
            match server.accept() {
                Ok((mut conn, _)) => {
                    // macOS can inherit the listener's nonblocking mode. Read the
                    // complete request with a timeout even when the body arrives later.
                    conn.set_nonblocking(false)?;
                    conn.set_read_timeout(Some(Duration::from_secs(5)))?;
                    conn.set_write_timeout(Some(Duration::from_secs(3)))?;
                    let code = manager.receive(&mut conn, &auth).unwrap_or(400);
                    let _ = write!(
                        conn,
                        "HTTP/1.1 {code} {}\r\nConnection: close\r\nContent-Length: 0\r\n\r\n",
                        if code == 204 { "No Content" } else { "Error" }
                    );
                }
                Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                    thread::sleep(Duration::from_millis(150))
                }
                Err(e) => return Err(e.into()),
            }
        }
    } else {
        let base = Url::parse(&args.summer.context("缺少服务地址")?)?;
        validate_origin(&base, args.allow_docker_host_http)?;
        let url = base.join("/rathole-agent/v1/config")?;
        let http = files::http(None, Duration::from_secs(8))?;
        while !STOP.load(Ordering::Relaxed) {
            manager.tick()?;
            match http
                .post(url.as_str())
                .set("Authorization", &auth)
                .set("Accept", "application/json")
                .send_bytes(&[])
            {
                Ok(r) if r.status() == 200 => {
                    if let Ok(v) =
                        serde_json::from_reader::<_, Value>(r.into_reader().take(2 * 1024 * 1024))
                    {
                        if (v["code"] == 10000 || v.get("code").is_none() && v["success"] == true)
                            && manager.apply(1, v["data"].clone()).is_ok()
                        {
                            if let Some(st) = &status {
                                st.set(manager.state())?;
                            }
                        }
                    }
                }
                Err(ureq::Error::Status(401 | 403, _)) => anyhow::bail!("管理认证被拒绝"),
                _ => {}
            }
            for _ in 0..25 {
                if STOP.load(Ordering::Relaxed) {
                    break;
                }
                thread::sleep(Duration::from_millis(200));
            }
        }
    }
    Ok(())
}

pub(crate) fn profile(args: &[String]) -> Result<Args> {
    use clap::Parser;
    let parsed = crate::Args::try_parse_from(
        ["summer-client", "network"]
            .into_iter()
            .chain(args.iter().map(String::as_str)),
    )
    .map_err(|_| anyhow::anyhow!("无法无损识别网络参数，已保留原件"))?;
    let crate::Action::Network(n) = parsed.command else {
        anyhow::bail!("配置类型错误")
    };
    ensure!(n.profile.is_none(), "网络配置不可嵌套");
    Ok(n)
}

pub(crate) fn validate_origin(base: &Url, docker: bool) -> Result<()> {
    ensure!(
        base.host().is_some()
            && base.username().is_empty()
            && base.password().is_none()
            && base.path() == "/"
            && base.query().is_none()
            && base.fragment().is_none()
            && (base.scheme() == "https"
                || base.scheme() == "http"
                    && (matches!(base.host_str(), Some("127.0.0.1" | "[::1]" | "localhost"))
                        || docker && base.host_str() == Some("host.docker.internal"))),
        "管理服务地址无效"
    );
    Ok(())
}
pub(crate) fn validate_password(pass: &str) -> Result<()> {
    ensure!(
        (12..=200).contains(&pass.encode_utf16().count())
            && !pass.trim().is_empty()
            && !pass.chars().any(char::is_control),
        "管理密码格式无效"
    );
    Ok(())
}
pub(crate) fn token_role(token: &str) -> Result<&'static str> {
    ensure!(
        token.len() == 66
            && token
                .bytes()
                .skip(2)
                .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase()),
        "令牌无效"
    );
    let mode = if token.starts_with("s_") {
        "server"
    } else if token.starts_with("c_") {
        "client"
    } else {
        anyhow::bail!("令牌无效")
    };
    Ok(mode)
}

pub(crate) fn valid_desired(d: &Value, role: &str) -> bool {
    d["mode"] == role
        && match d["state"].as_str() {
            Some("READY") => d["toml"].as_str().is_some_and(|s| {
                // A management push may never enroll a visitor or choose a peer key.
                !s.is_empty()
                    && !s
                        .parse::<toml::Value>()
                        .ok()
                        .and_then(|v| {
                            v.get("client")?
                                .get("services")?
                                .as_table()
                                .map(|services| {
                                    services
                                        .values()
                                        .any(|service| service.get("p2p").is_some())
                                })
                        })
                        .unwrap_or(false)
            }),
            Some(
                "PENDING" | "DISABLED" | "WAITING" | "REJECTED" | "REVOKED" | "DELETED" | "EXPIRED"
                | "NO_RULE",
            ) => true,
            _ => false,
        }
}
