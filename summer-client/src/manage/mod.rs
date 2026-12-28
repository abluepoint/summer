//! One JSON request per child. No listening socket, shell expansion or secrets
//! in argv. The caller only receives the allow-listed view of each connection.
mod model;
mod platform;
mod setup;
mod state;
mod store;
use anyhow::{bail, ensure, Context, Result};
use model::{Config, Source};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use state::Entry;
use std::{
    fs,
    io::Read,
    path::{Path, PathBuf},
};
use store::*;
use summer_client::private;

#[derive(Default, Deserialize)]
#[serde(rename_all = "camelCase", default, deny_unknown_fields)]
struct Request {
    version: u8,
    action: String,
    config: Config,
    secret: String,
    menu_files: Option<PathBuf>,
    setup: Option<setup::Setup>,
    enable: bool,
    confirmed: bool,
    #[serde(skip)]
    base: PathBuf,
    #[serde(skip)]
    peer_verified: bool,
}
fn entries(dir: &Path, ext: &str) -> Vec<PathBuf> {
    let mut files = fs::read_dir(dir)
        .into_iter()
        .flatten()
        .flatten()
        .map(|f| f.path())
        .filter(|p| p.extension().is_some_and(|s| s == ext))
        .collect::<Vec<_>>();
    files.sort();
    files
}
pub fn run() -> Result<()> {
    let mut input = String::new();
    std::io::stdin().take(1048577).read_to_string(&mut input)?;
    let result = (|| -> Result<Value> {
        ensure!(input.len() <= 1048576, "请求过大");
        let mut req: Request = serde_json::from_str(&input).context("管理请求格式错误")?;
        ensure!(req.version == 1, "不支持的管理接口版本");
        let home = PathBuf::from(std::env::var_os("HOME").context("HOME")?);
        req.base = home.join("Library/Application Support/abluepoint/summer-client");
        let read = matches!(
            req.action.as_str(),
            "list" | "detail" | "diagnose" | "validate" | "options"
        );
        private_dir(&req.base, !read)?;
        let _lock = if req.base.exists() {
            use rustix::fs::{flock, FlockOperation};
            let f = fs::File::open(&req.base)?;
            flock(
                &f,
                if read {
                    FlockOperation::LockShared
                } else {
                    FlockOperation::LockExclusive
                },
            )?;
            Some(f)
        } else {
            None
        };
        if let Some(s) = req.setup.take() {
            req.provision(s)
        } else {
            req.execute()
        }
    })();
    let mut output = match result {
        Ok(mut v) => {
            v["ok"] = json!(true);
            v
        }
        Err(e) => json!({"ok":false,"error":e.to_string()}),
    };
    output["version"] = json!(1);
    println!("{output}");
    Ok(())
}

impl Request {
    fn execute(&mut self) -> Result<Value> {
        let candidates = platform::file_profiles(&self.base, self.menu_files.as_deref());
        let mut all = vec![];
        let mut rows = vec![];
        for kind in ["runtime", "network"] {
            let dir = self.base.join(kind);
            private_dir(&dir, false)?;
            for p in entries(&dir, "json") {
                match Entry::load(self, &p, kind, &candidates) {
                    Ok(entry) => {
                        if self.action == "list" && entry.config.role != "server" {
                            rows.push(entry.row());
                        }
                        all.push(entry);
                    }
                    Err(err) => {
                        let config = Config {
                            kind: kind.into(),
                            name: stem(&p).unwrap_or_default(),
                            ..Default::default()
                        };
                        rows.push(json!({"error":err.to_string(),"state":"配置错误","config":config,"file":p}));
                    }
                }
            }
        }
        if self.action == "list" {
            state::dependencies(&mut rows);
            let candidates = [
                "/Applications/ChatGPT.app/Contents/Resources/codex-cli/CodexCLI.app/Contents/MacOS/codex",
                "/Applications/Codex.app/Contents/Resources/codex",
                "/opt/homebrew/bin/codex","/usr/local/bin/codex"
            ];
            let codex = all
                .iter()
                .find(|e| {
                    e.config.kind == "runtime"
                        && e.status.is_some()
                        && e.config.provider == crate::runtime::Provider::Codex
                        && Path::new(&e.config.codex).is_file()
                })
                .map(|e| e.config.codex.clone())
                .or_else(|| {
                    candidates
                        .into_iter()
                        .find(|p| Path::new(p).is_file())
                        .map(String::from)
                })
                .unwrap_or_default();
            return Ok(json!({"rows":rows,"codex":codex}));
        }
        let kind = self.config.kind.clone();
        ensure!(
            matches!(kind.as_str(), "runtime" | "network"),
            "请选择连接类型"
        );
        let old = if self.config.id.is_empty() {
            ensure!(
                matches!(self.action.as_str(), "validate" | "save"),
                "连接编号缺失"
            );
            self.config.id = random_id()?;
            None
        } else {
            let old = all
                .iter()
                .find(|e| e.config.kind == kind && e.config.id == self.config.id)
                .context("未找到连接，请刷新")?;
            ensure!(old.config.role != "server", "桌面不管理网络服务端");
            if self.action == "detail" {
                return Ok(json!({"row":old.row()}));
            }
            ensure!(
                self.config.revision == old.revision()?,
                "配置已变化，请重新打开"
            );
            Some(old)
        };
        let path = self
            .base
            .join(&kind)
            .join(format!("{}.json", self.config.id));
        if let Some(e) = old {
            if matches!(self.action.as_str(), "stop" | "restart" | "apply") {
                e.check_dependencies(&all)?;
            }
            match self.action.as_str() {
                "stop" => {
                    ensure!(self.confirmed, "请确认停止影响");
                    e.stop()?;
                    return message("连接已停止，登录启动设置保留");
                }
                "autostart" => {
                    e.autostart(self.enable)?;
                    return message("启动方式已更新");
                }
                "delete" => {
                    ensure!(
                        self.confirmed && !e.running() && !e.external,
                        "请先停止连接和关联的文件代理，再确认移除"
                    );
                    let mut changes = Changes::default();
                    changes.remove(&e.path)?;
                    if e.pending.exists() {
                        changes.remove(&e.pending)?;
                    }
                    e.job.retire()?;
                    if let Some(agent) = &e.agent {
                        agent.retire()?;
                    }
                    changes.commit(&self.base)?;
                    return message("已备份并移除本机连接，保留凭据及服务端登记");
                }
                "discard" => {
                    ensure!(e.pending.exists(), "没有待应用版本");
                    write(&e.pending, None)?;
                    return message("已放弃待应用版本");
                }
                "start" | "restart" | "diagnose" => {
                    self.config = e.config.clone();
                    self.secret.clear();
                }
                _ => {}
            }
            if e.pending.exists() && matches!(self.action.as_str(), "save" | "apply" | "validate") {
                let d = e.draft()?;
                ensure!(
                    d["config"]["revision"] == e.config.revision,
                    "外部配置已变化，请放弃待应用版本后重新编辑"
                );
                if self.action == "apply" {
                    self.config =
                        serde_json::from_value(d["config"].clone()).context("待应用配置损坏")?;
                }
                if self.secret.is_empty() {
                    self.secret = d["secret"].as_str().unwrap_or_default().into()
                }
            }
        }
        let mut changes = Changes::default();
        let mut source = if let Some(e) = old {
            e.src.clone()
        } else {
            Source::default()
        };
        let c = &self.config;
        let prev = old.map(|e| &e.config);
        ensure!(
            c.peer.is_some() == (kind == "network" && c.mode == "peer")
                && prev.is_none_or(|p| p.peer.is_some() == c.peer.is_some()),
            "请新建连接以更换配对方式"
        );
        ensure!(
            c.p2p.is_some() == (kind == "network" && c.mode == "visitor")
                && prev.is_none_or(|p| p.p2p.is_some() == c.p2p.is_some()),
            "请新建连接以切换 P2P 访问端"
        );
        ensure!(
            c.local_rules.is_none() || kind == "network" && c.mode == "push",
            "转发规则与连接类型不符"
        );
        ensure!(
            !c.name.trim().is_empty()
                && c.name.chars().count() <= 80
                && !c.name.chars().any(char::is_control),
            "请填写 1 至 80 字的连接名称"
        );
        let socket = c.socket()?;
        if c.kind == "runtime" && c.mode == "network" {
            let target = format!("127.0.0.1:{}", c.port);
            ensure!(
                all.iter().any(|e| e.config.role == "client"
                    && e.row()["targets"]
                        .as_array()
                        .is_some_and(|a| a.iter().any(|v| v == &target))),
                "没有转发到当前端口的网络客户端"
            );
        }
        let mut shared_listener = false;
        for other in &all {
            let o = &other.config;
            if c.kind == o.kind && c.id == o.id {
                continue;
            }
            ensure!(c.kind != o.kind || c.name != o.name, "已有同名连接");
            if let (Some(addr), Ok(Some(other_addr))) = (socket, o.socket()) {
                if addr.port() == other_addr.port() {
                    ensure!(
                        c.kind == "runtime" && o.kind == "runtime",
                        "端口已用于其他连接"
                    );
                    // A shared listener can only distinguish independent credentials.
                    // Check both persisted and staged credentials on apply.
                    let token = if self.secret.is_empty() {
                        summer_client::files::credential(&source.credential)?
                    } else {
                        self.secret.trim().to_owned()
                    };
                    let other_token = summer_client::files::credential(&other.src.credential)?;
                    ensure!(
                        token != other_token,
                        "共用端口的运行时必须使用各自的接入凭据"
                    );
                    if let Some(pid) = crate::runtime::shared_port::owner(addr.port()) {
                        shared_listener |= other.status.as_ref().is_some_and(|s| s["pid"] == pid);
                    }
                }
            }
            if let Some(id) = c.runtime_id() {
                ensure!(o.runtime_id() != Some(id), "该运行时已登记，不能重复连接");
            }
            if !self.secret.is_empty() && prev.is_some() {
                ensure!(
                    source.credential != other.src.credential,
                    "凭据由多个连接共用，请先核对并分离共享引用"
                );
            }
        }
        if let Some(addr) = socket {
            if !shared_listener
                && !old.is_some_and(|e| {
                    e.status.is_some() && e.config.socket().ok() == Some(Some(addr))
                })
            {
                std::net::TcpListener::bind(addr).context("监听地址不可用或端口已占用")?;
            }
        }
        if kind == "runtime" {
            c.check_runtime(&mut source, prev, self, &mut changes)?;
        } else {
            c.check_network(&mut source, prev, self, &mut changes)?;
        }
        let args = c.args(&source)?;
        if kind == "runtime" {
            let launch = crate::runtime::profile(&args, true)?;
            if c.codex_projects && self.action == "validate" {
                let (count, paths) = launch.projects()?;
                let first = paths.first().context("未找到可用的 Codex 项目目录")?;
                return Ok(
                    json!({"message":format!("配置检查通过，Codex 有 {count} 个可用项目"),"defaultDirectory":first}),
                );
            }
            if self.action == "diagnose" {
                let row = old.context("连接不存在")?.row();
                let (count, _) = launch.projects()?;
                let listener = match row["listening"].as_bool() {
                    Some(true) => "已监听",
                    Some(false) => "未监听",
                    None => "未确认",
                };
                let summary = if c.provider == crate::runtime::Provider::Codex {
                    format!("Codex App Server 正常 · 可用项目 {count} 个")
                } else {
                    format!("{} 可执行 · 授权目录 {count} 个", c.provider.name())
                };
                return message(&format!(
                    "{summary} · 端口{listener} · 通道{} · 文件{}",
                    row["state"].as_str().unwrap_or_default(),
                    row["filesState"].as_str().unwrap_or_default()
                ));
            }
        } else {
            crate::network::profile(&args)?;
        }
        let e = || old.context("连接不存在");
        match self.action.as_str() {
            "validate" if c.peer.is_some() => {
                return message("配对配置检查通过，未提交申请。目标端口由本机业务服务监听。")
            }
            "validate" => return message("配置、目录、凭据格式和端口检查通过"),
            "diagnose" => {
                return message(if e()?.status.is_some() {
                    "配置通过，网络进程运行中，转发目标需单独验证"
                } else {
                    "配置通过，网络进程未启动"
                });
            }
            "start" => {
                ensure!(!e()?.pending.exists(), "请先应用或放弃待应用版本");
                e()?.start()?;
                return message("连接已启动");
            }
            "restart" => {
                ensure!(self.confirmed && e()?.running(), "请确认重连影响与连接状态");
                e()?.stop()?;
                Entry::load(self, &path, &kind, &candidates)?.start()?;
                return message("已重启连接");
            }
            "save" | "apply" => {}
            _ => bail!("未知管理操作"),
        }
        let new = old.is_none();
        let running = old.is_some_and(Entry::running);
        let grants_changed = prev.is_none_or(|o| {
            o.codex_projects != c.codex_projects
                || o.files != c.files
                || o.grants != c.grants
                || o.policy != c.policy
                || c.files && source.files.is_none() && o.roots != c.roots
        });
        let shared = old.is_some_and(|e| e.src.files.is_some()) && !self.secret.is_empty();
        ensure!(
            self.confirmed
                || (!shared
                    && (!grants_changed || !c.files && !c.codex_projects)
                    && (!c.full || prev.is_some_and(|o| o.full))),
            "请确认凭据、执行权限和文件授权范围"
        );
        if self.action == "save"
            && (running
                || old.is_some_and(|e| {
                    e.pending.exists() || e.external && (shared || grants_changed)
                }))
        {
            let entry = e()?;
            let mut draft = c.clone();
            draft.revision = entry.config.revision.clone();
            let pending = json!({"version":1,"config":draft,"secret":self.secret});
            write(&entry.pending, Some(&pending.to_string()))?;
            return message("已保存待应用版本，当前连接未变");
        }
        if self.action == "apply" {
            let entry = e()?;
            ensure!(
                entry.pending.exists() && self.confirmed,
                "请先保存并确认应用"
            );
            ensure!(
                !entry.external || !(shared || grants_changed),
                "请先在原菜单停止文件代理，再应用共享凭据或授权"
            );
            changes.remove(&entry.pending)?;
        }
        if new {
            ensure!(!path.exists(), "连接已存在")
        }
        let mut profile = json!({"name":c.name,"args":args});
        if kind == "runtime" {
            profile["runtimeMode"] = json!(&c.mode);
        }
        if let Some(rules) = &c.local_rules {
            profile["localRules"] = json!(rules);
        }
        changes.put(&path, profile.to_string())?;
        if running {
            e()?.stop()?
        }
        let reload = || {
            Entry::load(
                self,
                &path,
                &kind,
                &platform::file_profiles(&self.base, self.menu_files.as_deref()),
            )
        };
        if let Err(err) = changes.commit(&self.base) {
            if running {
                reload()?
                    .start()
                    .context("保存失败，原连接恢复失败，请查看日志")?
            }
            return Err(err);
        }
        let apply = (|| -> Result<()> {
            let entry = reload()?;
            if let Some(agent) = &entry.agent {
                if !entry.external && !agent.loaded {
                    agent.set_auto(entry.config.files && entry.job.auto)?;
                }
            }
            if running {
                reload()?.start()?;
            }
            Ok(())
        })();
        if let Err(err) = apply {
            // A newly linked agent may already have a login item even when
            // the replacement runtime never became ready. Restore both jobs.
            let undo_agent = (|| -> Result<()> {
                if let Some(p) = &source.files {
                    let j = platform::Job::inspect(&self.base, "files", &c.id, p)?;
                    if let Some(previous) = old.and_then(|o| o.agent.as_ref()) {
                        if j.auto != previous.auto {
                            j.set_auto(previous.auto)?;
                        }
                    } else if j.auto {
                        j.retire()?;
                    }
                }
                Ok(())
            })();
            changes.restore(usize::MAX)?;
            undo_agent.context("已恢复配置，文件启动项恢复失败，请核对登录项")?;
            if running {
                reload()?
                    .start()
                    .context("配置已回退，原连接启动失败，请查看日志")?;
            }
            bail!("应用失败，已回退本机配置。{err}")
        }
        message(if new && c.peer.is_some() {
            "已保存。启动连接后将申请配对，请在服务端审核并添加同名、同协议的转发规则。"
        } else if running {
            "配置已应用"
        } else {
            "配置已保存，未启动连接"
        })
    }
}
fn message(text: &str) -> Result<Value> {
    Ok(json!({"message":text}))
}
