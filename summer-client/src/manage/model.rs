//! Private paths are derived from trusted local profiles, not supplied by the UI.
//! The on-disk launch format remains usable by existing 0.5 launch agents.
use super::*;
use crate::{files, network, runtime};
use std::os::unix::fs::PermissionsExt;
use url::Url;

#[derive(Serialize, Deserialize, Default, Clone)]
#[serde(default, deny_unknown_fields, rename_all = "camelCase")]
pub(super) struct Config {
    pub id: String,
    pub revision: String,
    pub kind: String,
    pub name: String,
    pub mode: String,
    pub port: String,
    pub address: String,
    pub runtime_id: String,
    pub provider: runtime::Provider,
    pub codex: String,
    pub home: String,
    pub roots: Vec<PathBuf>,
    pub codex_projects: bool,
    pub full: bool,
    pub upload: String,
    pub files: bool,
    pub policy: Option<files::Policy>,
    pub grants: Vec<files::Grant>,
    pub role: String,
    pub listen: String,
    pub cache: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub peer: Option<network::peer::Peer>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub p2p: Option<network::p2p::Options>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub local_rules: Option<network::rules::LocalRules>,
}

#[derive(Default, Clone)]
pub(super) struct Source {
    pub credential: PathBuf,
    pub cache: Option<PathBuf>,
    pub files: Option<PathBuf>,
    pub original: Value,
    pub file_data: Value,
}
fn string(v: Option<PathBuf>) -> String {
    v.map(|p| p.to_string_lossy().into_owned())
        .unwrap_or_default()
}
fn endpoint(data: &Value) -> Option<String> {
    Some(format!(
        "{}/api/v1/public/runtime-connections/{}/check-in",
        data["server"].as_str()?.trim_end_matches('/'),
        data["runtimeId"].as_str()?
    ))
}
pub(super) fn executable(p: &Path) -> Result<()> {
    ensure!(
        p.is_absolute() && p.is_file() && p.metadata()?.permissions().mode() & 0o111 != 0,
        "请选择可执行程序的完整路径"
    );
    Ok(())
}

impl Config {
    pub fn read(path: &Path, kind: &str, candidates: &[PathBuf]) -> Result<(Self, Source)> {
        let data = private(path)?;
        let p: crate::Profile =
            serde_json::from_str(&data).context("配置格式或字段无法识别，原件已保留")?;
        let mut src = Source::default();
        let mut c = Config {
            kind: kind.into(),
            id: stem(path)?,
            name: p.name,
            local_rules: p.local_rules,
            ..Default::default()
        };
        if kind == "network" {
            let n = network::profile(&p.args)?;
            if let Some(file) = n.visitor_file {
                let visitor = network::p2p::Visitor::read(&file)?;
                c.mode = "visitor".into();
                c.role = "client".into();
                c.listen = "127.0.0.1".into();
                c.address = visitor.relay;
                c.port = visitor.port;
                c.p2p = Some(visitor.p2p);
                src.credential = file;
            } else if let Some(file) = n.peer_file {
                let profile = network::peer::Profile::read(&file)?;
                ensure!(
                    profile.id == files::uuid(&c.id)? && profile.name == c.name,
                    "配对文件与连接不符"
                );
                c.mode = "peer".into();
                c.role = "client".into();
                c.peer = Some(profile.peer);
                src.credential = file;
            } else {
                let addr = n.manage_listen.context("客户端缺少管理监听地址")?;
                c.mode = "push".into();
                c.listen = addr.ip().to_string();
                c.port = addr.port().to_string();
                c.role = n.mode.context("缺少网络角色")?;
                src.credential = n.password_file.context("缺少管理密码文件")?;
            }
            c.cache = n.cache.is_some();
            src.cache = n.cache;
        } else {
            let launch = runtime::profile(&p.args, false)?;
            src.credential = launch.credential;
            let opts = launch.options;
            c.mode = p.runtime_mode.unwrap_or_else(|| "direct".into());
            ensure!(
                matches!(c.mode.as_str(), "direct" | "network"),
                "运行时连接方式无效"
            );
            c.port = launch.port.to_string();
            c.provider = opts.provider;
            c.codex = string(Some(opts.agent.unwrap_or(opts.codex)));
            c.home = string(opts.codex_home);
            c.roots = opts.roots;
            c.codex_projects = opts.codex_projects;
            c.full = opts.allow_full_access;
            c.files = opts.project_files;
            c.upload = string(opts.upload_after_turn);
            let raw = private(&src.credential)?;
            if raw.trim().starts_with('{') {
                src.original = serde_json::from_str(&raw).context("运行时凭据文件格式异常")?;
            }
            let mut url = src.original["url"].as_str().map(str::to_owned);
            for file in candidates {
                if !file.exists() {
                    continue;
                }
                let Some(v) = private(file)
                    .ok()
                    .and_then(|s| serde_json::from_str::<Value>(&s).ok())
                else {
                    continue;
                };
                if v["tokenFile"].as_str().map(Path::new) != Some(&src.credential) {
                    continue;
                }
                ensure!(
                    src.files.is_none() && !opts.project_files,
                    "同一凭据对应多个文件代理，请先核对归属"
                );
                let addr = endpoint(&v).context("文件代理缺少服务或运行时 ID")?;
                ensure!(
                    url.as_ref().is_none_or(|v| v == &addr),
                    "文件代理与运行时不匹配"
                );
                url = Some(addr);
                c.files = !file.with_extension("disabled").exists();
                c.policy = serde_json::from_value(v["codexProjects"].clone())
                    .context("动态授权格式错误")?;
                c.grants =
                    serde_json::from_value(v["grants"].clone()).context("项目授权格式错误")?;
                src.files = Some(file.clone());
                src.file_data = v;
            }
            if let Some(addr) = url {
                runtime::settings::endpoint(&addr, "check-in")?;
                let parsed = Url::parse(&addr)?;
                c.address = format!("{}/api/v1", parsed.origin().ascii_serialization());
                c.runtime_id = addr.split('/').rev().nth(1).unwrap_or_default().into();
            }
        }
        if let Some(local) = &c.local_rules {
            ensure!(
                c.mode == "push" && c.role == "client" && c.cache,
                "转发规则与连接类型不符"
            );
            network::peer::Rule::validate_all(&local.rules)?;
        }
        ensure!(src.credential.is_absolute(), "请核对凭据路径");
        Ok((c, src))
    }
    pub fn args(&self, s: &Source) -> Result<Vec<String>> {
        let mut args = Vec::new();
        let mut arg = |k: &str, v: &str| {
            args.push(k.to_owned());
            if !v.is_empty() {
                args.push(v.to_owned());
            }
        };
        if self.kind == "runtime" {
            arg("bridge", "");
            arg("--runtime-config", utf(&s.credential)?);
            arg("--port", &self.port);
            // Both direct TCP and an existing network forward terminate at this same loopback bridge.
            arg("--direct", "");
            if self.provider == runtime::Provider::Codex {
                arg("--codex", &self.codex);
            } else {
                arg("--provider", self.provider.name());
                arg("--agent", &self.codex);
            }
            for (key, val) in [
                ("--codex-home", &self.home),
                ("--upload-after-turn", &self.upload),
            ] {
                if !val.is_empty() {
                    arg(key, val)
                }
            }
            if self.codex_projects {
                ensure!(
                    self.roots.is_empty()
                        && self.upload.is_empty()
                        && self.policy.is_none()
                        && self.grants.is_empty()
                        && s.files.is_none(),
                    "使用 Codex 项目时不能附加手动目录、自动上传或旧代理"
                );
                arg("--codex-projects", "");
            }
            for p in &self.roots {
                arg("--execute-root", utf(p)?)
            }
            if self.files && s.files.is_none() {
                arg("--project-files", "")
            }
            if self.full {
                arg("--allow-full-access", "")
            }
        } else if self.mode == "visitor" {
            arg("--visitor-file", utf(&s.credential)?);
        } else if self.mode == "peer" {
            arg("--peer-file", utf(&s.credential)?);
        } else {
            arg("--manage-listen", &format!("{}:{}", self.listen, self.port));
            arg("--mode", "client");
            arg("--password-file", utf(&s.credential)?);
            if self.cache {
                arg("--cache", utf(s.cache.as_ref().context("缺少缓存路径")?)?)
            }
        }
        Ok(args)
    }
    pub fn socket(&self) -> Result<Option<std::net::SocketAddrV4>> {
        if self.kind == "network" && self.mode == "peer" {
            return Ok(None);
        }
        let port: u16 = self.port.parse().context("端口应为 1 到 65535")?;
        ensure!(port > 0, "端口不能为 0");
        let ip = if self.kind == "network" {
            self.listen.parse().context("请填写 IPv4 监听地址")?
        } else {
            std::net::Ipv4Addr::LOCALHOST
        };
        Ok(Some(std::net::SocketAddrV4::new(ip, port)))
    }
    pub fn runtime_id(&self) -> Option<&str> {
        (!self.runtime_id.is_empty() && self.kind == "runtime").then_some(self.runtime_id.as_str())
    }
    pub fn check_runtime(
        &self,
        src: &mut Source,
        old: Option<&Self>,
        req: &Request,
        changes: &mut Changes,
    ) -> Result<()> {
        let dir = private_dir(&req.base.join("credentials").join(&self.id), false)?;
        let new = old.is_none();
        ensure!(
            matches!(self.mode.as_str(), "direct" | "network"),
            "仅支持 TCP 直接连接或 TCP 通过网络连接"
        );
        let addr_changed =
            old.is_none_or(|o| o.address != self.address || o.runtime_id != self.runtime_id);
        let check_in =
            if self.address.is_empty() && self.runtime_id.is_empty() && !new && !addr_changed {
                None
            } else {
                let server = crate::oauth::service(&self.address)?;
                ensure!(
                    self.address == format!("{server}/api/v1"),
                    "服务地址须以 /api/v1 结尾"
                );
                let url = format!(
                    "{}/public/runtime-connections/{}/check-in",
                    self.address, self.runtime_id
                );
                runtime::settings::endpoint(&url, "check-in")?;
                Some(url)
            };
        ensure!(
            !addr_changed
                || new
                || old.is_some_and(|o| o.address.is_empty()) && !req.secret.is_empty(),
            "请新建连接以更换服务或运行时"
        );
        ensure!(
            old.is_none_or(|o| o.provider == self.provider),
            "请新建连接以更换运行时类型"
        );
        let bin = self
            .provider
            .executable(Path::new(&self.codex))
            .context("找不到执行程序，请重新选择")?;
        executable(&bin)?;
        if new {
            src.credential = dir.join("connection.json");
        }
        let update_directory = !self.codex_projects
            && old.is_some_and(|o| o.roots.first() != self.roots.first())
            && src.original.is_object();
        if !req.secret.is_empty() || new || addr_changed || update_directory {
            let token = if req.secret.is_empty() && !new && !addr_changed {
                files::credential(&src.credential)?
            } else {
                req.secret.trim().to_owned()
            };
            files::validate_credential(&token)?;
            let mut cred = if src.original.is_object() {
                src.original.clone()
            } else {
                json!({})
            };
            if let Some(url) = &check_in {
                cred["url"] = json!(url)
            }
            cred["token"] = json!(token);
            if new || update_directory {
                cred["defaultFilePath"] = json!(self.roots.first());
            }
            changes.put(&src.credential, cred.to_string())?;
        } else {
            files::credential(&src.credential)?;
        }
        for root in self.roots.iter().chain(self.grants.iter().map(|g| &g.root)) {
            let real = root.canonicalize().context("授权目录不存在")?;
            ensure!(
                real == *root
                    && !real.starts_with(&req.base)
                    && !req.base.starts_with(&real)
                    && !src.credential.starts_with(&real),
                "授权目录须为真实路径且不能覆盖私有配置"
            );
        }
        // A standalone profile keeps its existing allow/deny rules. New connections use the bridge.
        if src.files.is_some() || self.files && (self.policy.is_some() || !self.grants.is_empty()) {
            let file = src
                .files
                .get_or_insert_with(|| req.base.join("files").join(format!("{}.json", self.id)));
            let marker = file.with_extension("disabled");
            if !self.files {
                if !marker.exists() {
                    changes.put(&marker, "1".into())?;
                }
                return Ok(());
            }
            if marker.exists() {
                changes.remove(&marker)?;
            }
            let mut data = src.file_data.clone();
            if data.is_null() {
                let url = Url::parse(check_in.as_deref().context("请填写服务地址和运行时 ID")?)?;
                data = json!({"server":url.origin().ascii_serialization(),"runtimeId":self.runtime_id(),"tokenFile":src.credential,"allowLoopbackHttp":url.scheme()=="http"});
            }
            ensure!(
                self.policy.is_some() || !self.grants.is_empty(),
                "请设置动态项目或单独项目授权"
            );
            if let Some(p) = &self.policy {
                ensure!(
                    p.roots
                        .iter()
                        .all(|r| self.roots.iter().any(|root| r.starts_with(root))),
                    "文件目录必须在执行授权范围内，请单独调整文件授权"
                );
                if let Some(o) = old {
                    for g in &o.grants {
                        ensure!(
                            self.grants.iter().any(|x| x.enterprise == g.enterprise
                                && x.project == g.project
                                && x.root == g.root),
                            "动态授权开启时请保留独立项目及目录。清空读写账号可明确拒绝"
                        );
                    }
                }
            }
            if old.is_none_or(|o| o.policy != self.policy) {
                let updated = json!(self.policy);
                if let (Some(existing), Some(fields)) =
                    (data["codexProjects"].as_object_mut(), updated.as_object())
                {
                    existing.extend(fields.clone());
                } else {
                    data["codexProjects"] = updated;
                }
            }
            if data["grants"].is_null() || old.is_none_or(|o| o.grants != self.grants) {
                let mut grants = json!(self.grants);
                if let Some(previous) = data["grants"].as_array() {
                    for g in grants.as_array_mut().context("授权列表格式无效")? {
                        if let Some(original) = previous.iter().find(|o| {
                            o["enterprise"] == g["enterprise"] && o["project"] == g["project"]
                        }) {
                            let mut merged = original.clone();
                            merged
                                .as_object_mut()
                                .context("授权格式无效")?
                                .extend(g.as_object().unwrap().clone());
                            *g = merged;
                        }
                    }
                }
                data["grants"] = grants
            }
            files::validate_settings(data.clone(), file)
                .context("文件授权无效，请检查账号、项目 UUID、目录重叠或私有路径")?;
            if data != src.file_data {
                changes.put(file, data.to_string())?;
            }
        }
        Ok(())
    }
    pub fn check_network(
        &self,
        src: &mut Source,
        old: Option<&Self>,
        req: &Request,
        changes: &mut Changes,
    ) -> Result<()> {
        if let Some(p2p) = &self.p2p {
            ensure!(
                self.role == "client"
                    && self.mode == "visitor"
                    && !self.cache
                    && self.listen == "127.0.0.1"
                    && req.secret.is_empty(),
                "访问端只允许本机监听，不使用管理凭据"
            );
            let visitor = network::p2p::Visitor {
                relay: self.address.clone(),
                port: self.port.clone(),
                p2p: p2p.clone(),
            };
            visitor.validate()?;
            p2p.key()?;
            if old.is_none() {
                src.credential = req
                    .base
                    .join("credentials")
                    .join(&self.id)
                    .join("visitor.secret");
            }
            changes.put(&src.credential, serde_json::to_string(&visitor)?)?;
            return Ok(());
        }
        if let Some(peer) = &self.peer {
            ensure!(
                self.role == "client"
                    && self.mode == "peer"
                    && self.port.is_empty()
                    && self.listen.is_empty()
                    && !self.cache
                    && req.secret.is_empty(),
                "主动配对不使用管理监听地址或管理密码"
            );
            ensure!(
                req.action == "validate"
                    || req.confirmed
                    || old.is_some_and(|c| c.peer == self.peer),
                "请确认本机转发目标"
            );
            peer.validate()?;
            network::p2p::check_keys(&peer.rules)?;
            ensure!(
                old.is_some() || !peer.rules.is_empty(),
                "请添加本机转发目标"
            );
            let profile = if let Some(previous) = old {
                let mut profile = network::peer::Profile::read(&src.credential)?;
                ensure!(
                    previous.name == self.name
                        && profile.peer.remote_url == peer.remote_url
                        && profile.peer.purpose == peer.purpose,
                    "更换服务端、名称或用途请新建配对"
                );
                profile.peer = peer.clone();
                profile
            } else {
                ensure!(req.peer_verified, "新建配对需要按登录账号自动配置");
                src.credential = req
                    .base
                    .join("credentials")
                    .join(&self.id)
                    .join("peer.secret");
                network::peer::Profile::new(
                    files::uuid(&self.id)?,
                    self.name.clone(),
                    peer.clone(),
                )?
            };
            changes.put(&src.credential, serde_json::to_string(&profile)?)?;
            return Ok(());
        }
        ensure!(
            self.role == "client" && self.mode == "push",
            "仅管理网络客户端"
        );
        ensure!(
            self.mode != "push"
                || self
                    .listen
                    .parse::<std::net::Ipv4Addr>()
                    .is_ok_and(|ip| ip.is_loopback())
                || req.confirmed
                || req.action == "validate"
                || old.is_some_and(|o| o.listen == self.listen),
            "请确认非环回管理地址的访问范围"
        );
        if old.is_none() {
            src.credential = req
                .base
                .join("credentials")
                .join(&self.id)
                .join("network.secret");
        }
        if !req.secret.is_empty() {
            changes.put(&src.credential, req.secret.clone())?;
        }
        let secret = changes.read(&src.credential).context("请输入管理凭据")?;
        network::validate_password(secret.trim_end_matches(['\r', '\n']))?;
        if self.cache && src.cache.is_none() {
            src.cache = Some(req.base.join("network").join(format!(
                "{}-{}.cache",
                self.id,
                random_id()?
            )));
        }
        let changed = old.and_then(|c| c.local_rules.as_ref()) != self.local_rules.as_ref();
        ensure!(
            !changed || req.action == "validate" || req.confirmed,
            "请确认本机转发规则"
        );
        if let Some(local) = &self.local_rules {
            network::peer::Rule::validate_all(&local.rules)?;
            network::p2p::check_keys(&local.rules)?;
            ensure!(
                self.cache && src.cache.as_ref().is_some_and(|p| p.is_file()),
                "请先接收服务端配置"
            );
        }
        if self.cache && src.cache.as_ref().is_some_and(|p| p.exists()) {
            let v = read_json(src.cache.as_ref().unwrap())?;
            let d = v.get("desired").unwrap_or(&v);
            ensure!(
                d["mode"] == self.role && network::valid_desired(d, &self.role),
                "转发缓存无效或角色不符"
            );
            if let Some(local) = self.local_rules.as_ref().filter(|_| changed) {
                let current = d["toml"]
                    .as_str()
                    .and_then(network::rules::LocalRules::from_toml);
                ensure!(
                    d["state"] == "READY" && current.is_some_and(|source| source.matches(local)),
                    "服务端或配对已变化，请刷新后重新确认转发规则"
                );
            }
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn files_switch_round_trips_without_standalone_profile() -> Result<()> {
        let temp = tempfile::tempdir()?;
        let base = temp.path().canonicalize()?;
        std::fs::set_permissions(&base, std::fs::Permissions::from_mode(0o700))?;
        let credential = base.join("credential");
        write(&credential, Some(&"a".repeat(43)))?;
        let src = Source {
            credential,
            ..Default::default()
        };
        let profile = base.join("test.json");
        let mut config = Config {
            kind: "runtime".into(),
            files: true,
            codex: "/usr/bin/true".into(),
            port: "18686".into(),
            roots: vec![base.join("project")],
            ..Default::default()
        };
        for enabled in [true, false] {
            config.files = enabled;
            let args = config.args(&src)?;
            assert_eq!(args.iter().any(|v| v == "--project-files"), enabled);
            write(
                &profile,
                Some(&json!({"name":"demo","args":args}).to_string()),
            )?;
            let (reopened, source) = Config::read(&profile, "runtime", &[])?;
            assert_eq!(reopened.files, enabled);
            assert!(source.files.is_none());
        }
        Ok(())
    }
}
