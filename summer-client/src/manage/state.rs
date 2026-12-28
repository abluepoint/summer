use super::*;
use crate::network::rules::{service_name, LocalRules};
use platform::{live_status, Job};
use std::time::UNIX_EPOCH;
pub(super) struct Entry {
    pub path: PathBuf,
    pub config: Config,
    pub src: Source,
    pub job: Job,
    pub agent: Option<Job>,
    pub status: Option<Value>,
    pub external: bool,
    pub pending: PathBuf,
}
impl Entry {
    pub fn load(req: &Request, path: &Path, kind: &str, candidates: &[PathBuf]) -> Result<Self> {
        let (mut config, src) = Config::read(path, kind, candidates)?;
        let job = Job::inspect(&req.base, kind, &config.id, path)?;
        let status = live_status(path);
        let agent = src
            .files
            .as_ref()
            .map(|p| Job::inspect(&req.base, "files", &config.id, p))
            .transpose()?;
        let external = src.files.as_ref().is_some_and(|p| {
            if agent.as_ref().is_some_and(|j| j.loaded) {
                return false;
            }
            if live_status(p).is_some() {
                return true;
            }
            if !cfg!(target_os = "macos") {
                return false;
            }
            let tail = format!("/summer-client files {}", p.display());
            std::process::Command::new("/bin/ps")
                .args([
                    "-U",
                    &rustix::process::getuid().as_raw().to_string(),
                    "-ww",
                    "-o",
                    "command=",
                ])
                .output()
                .is_ok_and(|o| {
                    String::from_utf8_lossy(&o.stdout)
                        .lines()
                        .any(|l| l.ends_with(&tail))
                })
        });
        let pending = path.with_extension("pending");
        let mut paths: Vec<&Path> = vec![path, &src.credential];
        let marker = src.files.as_ref().map(|p| p.with_extension("disabled"));
        if let Some(p) = &src.files {
            paths.push(p)
        }
        if let Some(m) = &marker {
            paths.push(m)
        }
        config.revision = revision(&paths)?;
        Ok(Self {
            path: path.to_owned(),
            config,
            src,
            job,
            agent,
            status,
            external,
            pending,
        })
    }
    pub fn running(&self) -> bool {
        self.job.loaded || self.status.is_some() || self.agent.as_ref().is_some_and(|j| j.loaded)
    }
    pub fn check_dependencies(&self, all: &[Self]) -> Result<()> {
        if self.config.kind != "network" || !self.running() {
            return Ok(());
        }
        let row = self.row();
        let targets = row["targets"].as_array().context("无法确认转发目标")?;
        for e in all
            .iter()
            .filter(|e| e.config.kind == "runtime" && e.running())
        {
            if targets
                .iter()
                .filter_map(Value::as_str)
                .any(|addr| local_target(addr, &e.config.port))
            {
                e.check_stop()
                    .context("关联运行时正在执行或暂时无法确认空闲，请稍后再操作")?;
            }
        }
        Ok(())
    }
    pub fn check_stop(&self) -> Result<()> {
        let latest = live_status(&self.path);
        if let Some(s) = latest.as_ref() {
            ensure!(self.job.matches(s), "外部连接，请使用原启动器停止");
            ensure!(s["busy"] != true, "仍有执行任务，请稍后应用");
            if self.config.kind == "runtime" && s.get("busy").is_none() {
                ensure!(
                    s["state"] != "在线",
                    "旧版在线连接无法确认任务是否空闲，请先保存，待安全断开后应用"
                )
            }
        }
        Ok(())
    }
    pub fn stop(&self) -> Result<()> {
        self.check_stop()?;
        self.job.stop()?;
        if let Some(agent) = &self.agent {
            if let Err(e) = agent.stop() {
                if self.job.loaded {
                    self.job.start()?
                }
                return Err(e);
            }
        }
        Ok(())
    }
    pub fn start(&self) -> Result<()> {
        ensure!(!self.job.loaded && self.status.is_none(), "连接已启动");
        self.job.start()?;
        if let Some(agent) = &self.agent {
            if self.config.files && !self.external && !agent.loaded {
                if let Err(e) = agent.start() {
                    let mut job = self.job.clone();
                    job.loaded = true;
                    job.stop()?;
                    return Err(e);
                }
            }
        }
        Ok(())
    }
    pub fn autostart(&self, on: bool) -> Result<()> {
        self.job.set_auto(on)?;
        if let Some(agent) = &self.agent {
            let desired = on && self.config.files && !self.external;
            if let Err(e) = agent.set_auto(desired) {
                let mut j = self.job.clone();
                j.auto = on;
                j.set_auto(self.job.auto)?;
                return Err(e);
            }
        }
        Ok(())
    }
    pub fn draft(&self) -> Result<Value> {
        let mut value = read_json(&self.pending)?;
        let c: Config =
            serde_json::from_value(value["config"].take()).context("待应用版本格式无效")?;
        ensure!(
            value["version"] == 1 && c.kind == self.config.kind && c.id == self.config.id,
            "待应用版本归属不一致"
        );
        value["config"] = json!(c);
        Ok(value)
    }
    pub fn row(&self) -> Value {
        let c = &self.config;
        let mut state = self
            .status
            .as_ref()
            .and_then(|s| s["state"].as_str())
            .unwrap_or(if self.job.loaded {
                "运行异常"
            } else {
                "已停止"
            })
            .to_string();
        let mut notes = vec![];
        let mut targets = vec![];
        let mut offered_rules = None;
        if c.kind == "network" {
            if let Some(p2p) = &c.p2p {
                notes.push(format!(
                    "P2P 访问端 · {} · 127.0.0.1:{} → {}",
                    p2p.label(),
                    c.port,
                    c.address
                ));
            }
            if let Some(peer) = &c.peer {
                notes.push(format!("配对服务端 {}", peer.remote_url));
                let active = self
                    .status
                    .as_ref()
                    .and_then(|s| s["activeRules"].as_array());
                for rule in &peer.rules {
                    if let Some(p2p) = &rule.p2p {
                        notes.push(format!("{} · P2P 服务端 · {}", rule.name, p2p.label()));
                    }
                    let target = format!("127.0.0.1:{}", rule.port);
                    let matched = active.is_some_and(|a| a.iter().any(|name| name == &rule.name));
                    if matched && rule.protocol == "tcp" && rule.p2p.is_none() {
                        targets.push(target.clone());
                    }
                    notes.push(format!(
                        "{} · {} → {target} · {}",
                        rule.name,
                        rule.protocol.to_uppercase(),
                        if matched { "已匹配" } else { "未启用" }
                    ));
                }
            }
            if let Some(cache) = self.src.cache.as_ref().filter(|p| p.exists()) {
                if let Ok(v) = read_json(cache) {
                    let d = v.get("desired").unwrap_or(&v);
                    let code = d["state"].as_str().unwrap_or("");
                    if code != "READY" && self.status.is_some() {
                        state = crate::network::state_name(code).into()
                    }
                    let revision = v["revision"].as_u64().unwrap_or(1);
                    notes.push(format!(
                        "配置版本 {revision} · {}",
                        if code == "READY" {
                            "已下发"
                        } else {
                            crate::network::state_name(code)
                        }
                    ));
                    if let Some(toml) = d["toml"].as_str().filter(|_| code == "READY") {
                        offered_rules = LocalRules::from_toml(toml);
                        if c.local_rules.is_none() && offered_rules.is_none() {
                            targets = rules(toml, &mut notes);
                        }
                    }
                } else {
                    notes.push("缓存无法读取，请核对权限".into())
                }
            }
            if let Some(local) = c.local_rules.as_ref().or(offered_rules.as_ref()) {
                notes.push(format!("公网服务 {}", local.server));
                for rule in &local.rules {
                    if let Some(p2p) = &rule.p2p {
                        notes.push(format!("{} · P2P 服务端 · {}", rule.name, p2p.label()));
                    }
                    let target = format!("127.0.0.1:{}", rule.port);
                    let matched = offered_rules
                        .as_ref()
                        .is_some_and(|source| source.matches(local) && source.contains(rule));
                    if matched && rule.protocol == "tcp" && rule.p2p.is_none() {
                        targets.push(target.clone());
                    }
                    let pending = if matched { "" } else { " · 待匹配" };
                    notes.push(format!(
                        "{} · {} → {target}{pending}",
                        rule.name,
                        rule.protocol.to_uppercase()
                    ));
                }
                if local.rules.is_empty() {
                    notes.push("未设置本机转发目标".into());
                }
            }
        }
        let bridge = if c.kind == "runtime" {
            self.status
                .as_ref()
                .and_then(|s| s["pid"].as_u64())
                .and_then(|pid| super::platform::bridge_peer(pid as u32, &c.port))
        } else {
            None
        };
        if bridge.is_some_and(|(listening, _)| !listening) {
            state = "运行异常".into();
        }
        let live_files = self
            .status
            .as_ref()
            .filter(|_| self.src.files.is_none())
            .and_then(|s| s["projectFiles"].as_bool())
            .unwrap_or(c.files);
        let files = if self.external {
            "原菜单或外部代理"
        } else if self.agent.as_ref().is_some_and(|j| j.pid.is_some()) {
            "代理运行中"
        } else if live_files && self.src.files.is_none() {
            if state == "在线" {
                "已开启"
            } else {
                "等待运行时连接"
            }
        } else if live_files {
            "代理未运行"
        } else {
            "未启用"
        };
        let pending = self.pending.exists();
        let mut edit = json!(c);
        let mut error = String::new();
        if pending {
            if let Ok(p) = self.draft() {
                if p["config"]["revision"] == c.revision {
                    edit = p["config"].clone()
                } else {
                    error = "当前配置已变化，请放弃待应用版本后重新编辑".into()
                }
            } else {
                error = "待应用版本损坏，请放弃后重新编辑".into()
            }
        }
        edit["revision"] = json!(self.revision().unwrap_or_default());
        let modified = self
            .src
            .cache
            .as_ref()
            .and_then(|p| {
                p.metadata()
                    .ok()?
                    .modified()
                    .ok()?
                    .duration_since(UNIX_EPOCH)
                    .ok()
            })
            .map(|t| t.as_secs());
        json!({"config":edit,"state":state,"offeredRules":offered_rules,
            "liveFullAccess":self.status.as_ref().and_then(|s| s["fullAccess"].as_bool()),
            "listening":bridge.map(|b| b.0), "forwardPid":bridge.and_then(|b| b.1),
            "liveCodexProjects":c.codex_projects,"filesState":files,"notes":notes,"targets":targets,"cacheTime":modified,
            "running":self.running(),"auto":self.job.auto,"pid":self.job.pid,"pending":pending,"error":error,
            "busy":self.status.as_ref().is_some_and(|s|s["busy"]==true),"log":self.job.log,
            "liveName":c.name,"livePort":c.port,"liveMode":c.mode,"liveKind":c.kind,"liveRole":c.role,
            "liveFiles":live_files,"liveAccess":c.policy.as_ref().map(|p|&p.access),"liveRootCount":c.roots.len(),
            "liveDefault":c.roots.first(),"liveGrantCount":c.grants.len()})
    }
    pub fn revision(&self) -> Result<String> {
        if self.pending.exists() {
            return Ok(format!(
                "{}-{}",
                self.config.revision,
                revision(&[&self.pending])?
            ));
        }
        Ok(self.config.revision.clone())
    }
}

fn rules(text: &str, notes: &mut Vec<String>) -> Vec<String> {
    let Ok(t) = text.parse::<toml::Value>() else {
        notes.push("无法识别转发规则".into());
        return vec![];
    };
    let mut targets = vec![];
    for role in ["client", "server"] {
        let Some(section) = t.get(role) else { continue };
        if let Some(remote) = address(section, "remote_addr") {
            notes.push(format!("公网服务 {remote}"))
        }
        if let Some(services) = section.get("services").and_then(|s| s.as_table()) {
            for (key, service) in services {
                if let Some(target) =
                    address(service, "local_addr").or_else(|| address(service, "bind_addr"))
                {
                    let protocol = service
                        .get("type")
                        .and_then(|v| v.as_str())
                        .unwrap_or("tcp");
                    if let Some((_, name)) = service_name(key, protocol) {
                        notes.push(format!("{name} · {} → {target}", protocol.to_uppercase()));
                    } else {
                        notes.push(format!("转发目标 {target}"));
                    }
                    if protocol != "tcp" {
                        continue;
                    }
                    targets.push(target.to_owned());
                }
            }
        }
    }
    targets
}
fn address<'a>(table: &'a toml::Value, k: &str) -> Option<&'a str> {
    let addr = table.get(k)?.as_str()?;
    let (host, port) = addr.rsplit_once(':')?;
    (port.parse::<u16>().is_ok()
        && host
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b".-:[]".contains(&b)))
    .then_some(addr)
}
fn local_target(target: &str, port: &str) -> bool {
    !port.is_empty()
        && (target == format!("127.0.0.1:{port}") || target == format!("localhost:{port}"))
}
pub(super) fn dependencies(rows: &mut [Value]) {
    for i in 0..rows.len() {
        let Some(targets) = rows[i]["targets"].as_array() else {
            continue;
        };
        let mut notes = vec![];
        for target in targets.iter().filter_map(Value::as_str) {
            let names: Vec<_> = rows
                .iter()
                .filter(|r| {
                    r["liveKind"] == "runtime"
                        && r["livePort"]
                            .as_str()
                            .is_some_and(|p| local_target(target, p))
                })
                .filter_map(|r| r["liveName"].as_str())
                .collect();
            if names.is_empty() {
                continue;
            }
            let name = if names.len() == 1 {
                names[0].to_string()
            } else {
                format!("共享端口（{}）", names.join("、"))
            };
            notes.push(json!(format!("{target} → {name}")));
        }
        rows[i]["notes"].as_array_mut().unwrap().extend(notes);
    }
}
