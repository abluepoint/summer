//! Automatic provisioning runs only after a separate browser consent. Never
//! return a deployment password or a newly issued runtime key to the window.
use super::*;
use crate::network::peer;
use crate::{files, oauth};
use std::time::Duration;

const CLIENTS: &str = "/api/v1/platform/rathole-connections/clients";
const FORWARDS: &str = "/api/v1/platform/rathole-connections/servers/forwards?appServerOnly=true";

#[derive(Default, Deserialize, Clone)]
#[serde(rename_all = "camelCase", deny_unknown_fields, default)]
pub(super) struct Setup {
    pub server: String,
    pub user: String,
    pub tenant: String,
    pub network: String,
    pub forward: String,
    pub client: String,
    pub via: bool,
}

struct Login {
    origin: String,
    token: String,
    claims: Value,
    _lock: fs::File,
}
impl Login {
    fn peer_servers(&self) -> Result<Vec<Value>> {
        let data = self.api(&format!("{CLIENTS}/server-options"), None)?;
        peer_servers(&data, &self.origin)
    }
    fn registered_clients(&self) -> Result<Vec<Value>> {
        let data = self.api(CLIENTS, None)?;
        Ok(data
            .as_array()
            .context("客户端清单格式错误")?
            .iter()
            .filter(|c| c["managementUrl"].is_string())
            .map(|c| json!({"id":c["id"],"name":c["name"],"address":c["managementUrl"]}))
            .collect())
    }
    fn open(s: &Setup) -> Result<Self> {
        let origin = oauth::service(&s.server)?;
        let account = oauth::Account::new(&origin)?;
        let lock = account.lock()?;
        let mut tokens = oauth::Tokens::load(&account)?;
        let token = tokens.access(&account, false)?.to_owned();
        ensure!(
            tokens.username()? == s.user,
            "登录账号已变化，请重新打开表单"
        );
        ensure!(tokens.can_setup(), "请在登录时勾选连接自动配置并完成授权");
        Ok(Self {
            origin,
            token,
            claims: tokens.claims()?,
            _lock: lock,
        })
    }
    fn tenants(&self) -> Vec<Value> {
        self.claims["enterprise_memberships"].as_array().into_iter().flatten()
            .filter(|m|m["status"]=="ACTIVE" && m["enterpriseId"].is_string())
            .map(|m|json!({"id":m["enterpriseId"],"name":m["enterpriseName"].as_str().unwrap_or_default()})).collect()
    }
    fn api(&self, path: &str, body: Option<Value>) -> Result<Value> {
        let http = files::http(None, Duration::from_secs(15))?;
        let call = http
            .request(
                if body.is_some() { "POST" } else { "GET" },
                &format!("{}{path}", self.origin),
            )
            .set("Authorization", &format!("Bearer {}", self.token))
            .set("Accept", "application/json");
        let result = if let Some(v) = body {
            call.send_json(v)
        } else {
            call.call()
        };
        let reply = match result {
            Ok(r) if matches!(r.status(), 200 | 201) => r,
            Err(ureq::Error::Status(401, _)) => bail!("桌面登录已过期，请重新登录"),
            Err(ureq::Error::Status(403, _)) => {
                bail!("当前账号未获此操作权限，或服务尚未支持自动配置")
            }
            Err(ureq::Error::Status(409, _)) => {
                bail!("已有同名连接或管理地址已登记，请选择已有连接")
            }
            Err(ureq::Error::Status(400, _)) => {
                bail!("服务拒绝配置，请核对名称、目录、端口及转发规则")
            }
            _ => bail!("未收到配置确认，请到服务端核对登记结果，客户端不会自动重试"),
        };
        let mut v: Value = serde_json::from_reader(reply.into_reader().take(1024 * 1024))
            .context("自动配置响应无效")?;
        ensure!(v["code"] == 10000, "服务未接受配置，请核对权限");
        Ok(v["data"].take())
    }
}

fn peer_servers(data: &Value, origin: &str) -> Result<Vec<Value>> {
    Ok(data
        .as_array()
        .context("服务端清单格式错误")?
        .iter()
        .filter_map(|s| {
            let raw = s["remoteUrl"].as_str()?;
            let url = peer::endpoint(raw).ok()?;
            (s["enabled"] == true && peer::origin(&url) == origin)
                .then(|| json!({"id":s["id"],"name":s["name"],"address":raw}))
        })
        .collect())
}

fn valid_id(s: &str) -> Result<()> {
    ensure!(
        !s.is_empty()
            && s.len() <= 128
            && s.bytes()
                .all(|x| x.is_ascii_alphanumeric() || b"-_".contains(&x)),
        "连接编号无效"
    );
    Ok(())
}

impl Request {
    pub(super) fn provision(&mut self, mut s: Setup) -> Result<Value> {
        let login = Login::open(&s)?;
        let remote_new = self.config.kind == "network"
            && self.config.id.is_empty()
            && login.origin.starts_with("https://");
        let tenants = login.tenants();
        if self.action == "options" {
            if remote_new {
                // Older deployments can still supply a matching management password.
                // Discovery and the optional list of registered clients have separate permissions.
                let clients = login
                    .registered_clients()
                    .unwrap_or_default()
                    .into_iter()
                    .filter(|client| {
                        client["address"]
                            .as_str()
                            .and_then(|url| url.strip_prefix("http://"))
                            .and_then(|addr| addr.parse::<std::net::SocketAddrV4>().ok())
                            .is_some_and(|addr| addr.ip().is_loopback())
                    })
                    .collect::<Vec<_>>();
                return match login.peer_servers() {
                    Ok(servers) => Ok(json!({"peerServers":servers, "clients":clients})),
                    Err(error) if !clients.is_empty() => {
                        Ok(json!({"clients":clients, "message":error.to_string()}))
                    }
                    Err(error) => Err(error),
                };
            }
            let clients = if self.config.kind == "network" {
                login.registered_clients()?
            } else {
                Vec::new()
            };
            let forwards = if s.via {
                let data = login.api(FORWARDS, None)?;
                data.as_array()
                    .context("转发清单格式错误")?
                    .iter()
                    .filter(|r| {
                        r["protocol"] == "tcp"
                            && !r["name"]
                                .as_str()
                                .unwrap_or_default()
                                .starts_with("appserver_")
                    })
                    .map(|r| json!({"id":r["id"],"name":r["name"],"address":r["address"]}))
                    .collect()
            } else {
                Vec::new()
            };
            return Ok(
                json!({"tenants":tenants,"clients":clients,"forwards":forwards,
                "canRegister":self.config.id.is_empty() && local_registration(&login.origin)}),
            );
        }
        ensure!(
            self.action == "save" || self.action == "validate",
            "自动配置操作无效"
        );
        let saving = self.action == "save";
        ensure!(!saving || self.confirmed, "请确认自动配置");
        if self.config.mode == "peer" {
            ensure!(
                remote_new && s.client.is_empty() && !s.via,
                "请使用当前远端账号新建配对"
            );
            let peer = self.config.peer.as_ref().context("缺少配对配置")?;
            ensure!(
                login
                    .peer_servers()?
                    .iter()
                    .any(|item| item["address"] == peer.remote_url),
                "请选择当前服务已启用的 WSS 地址"
            );
            self.peer_verified = true;
            return self.execute();
        }
        let c = &mut self.config;
        let runtime = c.kind == "runtime";
        let mut pair = None;
        let mut url = String::new();
        if runtime {
            ensure!(c.id.is_empty(), "已有运行时使用原凭据，不自动轮换");
            valid_id(&s.tenant)?;
            ensure!(
                tenants.iter().any(|m| m["id"] == s.tenant),
                "请选择当前账号的有效租户"
            );
            ensure!(
                c.mode == if s.via { "network" } else { "direct" }
                    && (c.codex_projects || !c.roots.is_empty()),
                "请先选择执行目录"
            );
            if s.via {
                valid_id(&s.network)?;
                valid_id(&s.forward)?;
                let path = self
                    .base
                    .join("network")
                    .join(format!("{}.json", s.network));
                let e = Entry::load(self, &path, "network", &[])?;
                let target = format!("127.0.0.1:{}", self.config.port);
                ensure!(
                    e.config.role == "client"
                        && e.row()["targets"]
                            .as_array()
                            .is_some_and(|a| a.iter().any(|v| v == &target)),
                    "所选网络连接没有转发到该运行时端口，请先核对服务端规则"
                );
                let options = login.api(FORWARDS, None)?;
                let rule = options
                    .as_array()
                    .and_then(|rows| {
                        rows.iter().find(|r| {
                            r["id"] == s.forward
                                && r["protocol"] == "tcp"
                                && !r["name"]
                                    .as_str()
                                    .unwrap_or_default()
                                    .starts_with("appserver_")
                        })
                    })
                    .context("请选择已批准的 TCP 转发规则")?;
                if let Some(peer) = &e.config.peer {
                    ensure!(
                        rule["pairId"] == files::uuid(&e.config.id)?
                            && peer::origin(&peer::endpoint(&peer.remote_url)?) == login.origin
                            && peer.rules.iter().any(|r| r.protocol == "tcp"
                                && r.p2p.is_none()
                                && r.port == self.config.port
                                && rule["name"] == r.name),
                        "所选 TCP 规则与主动配对或本机目标不符"
                    );
                }
                pair = Some(rule["pairId"].clone());
            }
            self.config.address = format!("{}/api/v1", login.origin);
            self.config.runtime_id = files::uuid(&random_id()?)?;
            self.secret = oauth::nonce()?;
        } else {
            ensure!(
                c.kind == "network" && c.role == "client" && c.mode == "push",
                "自动配置仅支持客户端管理密码"
            );
            let addr = c.socket()?.context("缺少管理地址")?;
            ensure!(addr.ip().is_loopback(), "自动配置仅接受本机环回管理端口");
            url = format!("http://{addr}");
            if s.client.is_empty() {
                ensure!(c.id.is_empty(), "已有连接请从已登记客户端获取密码");
                ensure!(
                    local_registration(&login.origin),
                    "远端新连接请使用主动配对，请更新客户端后重新打开表单"
                );
                self.secret = oauth::nonce()?;
            } else {
                valid_id(&s.client)?;
                let clients = login.api(CLIENTS, None)?;
                ensure!(
                    clients.as_array().is_some_and(|rows| rows
                        .iter()
                        .any(|r| r["id"] == s.client && r["managementUrl"] == url)),
                    "所选客户端与本机管理地址不符"
                );
                self.secret = oauth::nonce()?;
            }
        }
        // Validate the complete local plan before issuing any mutating request.
        let original_id = self.config.id.clone();
        self.action = "validate".into();
        let validated = self.execute()?;
        self.config.id = original_id;
        if !saving {
            return message("本机配置检查通过。保存时将按当前账号权限申请凭据");
        }
        self.action = "save".into();
        let c = &self.config;
        if runtime {
            let directory = if c.codex_projects {
                validated["defaultDirectory"]
                    .as_str()
                    .context("没有可用的 Codex 项目目录")?
            } else {
                utf(&c.roots[0])?
            };
            let mut body =
                json!({"name":c.name,"provider":"CODEX_APP_SERVER","localDirectory":directory});
            if let Some(pair) = pair {
                body["ratholePairId"] = pair;
                body["appServerForwardId"] = json!(s.forward);
            } else {
                body["appServerAddress"] = json!(format!("tcp://127.0.0.1:{}", c.port));
            }
            let data = login.api(
                &format!("/api/v1/enterprises/{}/runtime-connections", s.tenant),
                Some(body),
            )?;
            let id = files::uuid(data["runtime"]["id"].as_str().context("缺少运行时 ID")?)?;
            self.secret = data["token"]
                .as_str()
                .context("服务端未返回接入凭据")?
                .into();
            files::validate_credential(&self.secret)?;
            self.config.runtime_id = id;
        } else if s.client.is_empty() {
            let data = login.api(
                &format!("{CLIENTS}/management"),
                Some(json!({"name":c.name,"managementUrl":url,"password":self.secret})),
            )?;
            s.client = data["id"].as_str().context("未收到客户端编号")?.into();
        } else {
            let data = login.api(
                &format!("{CLIENTS}/{}/management/password", s.client),
                Some(json!({})),
            )?;
            self.secret = data["password"]
                .as_str()
                .context("该客户端未保存管理密码，已保留原配置")?
                .into();
            crate::network::validate_password(&self.secret)?;
        }
        let saved = self.execute();
        if saved.is_err() && runtime {
            let path = self
                .base
                .join("credentials")
                .join(random_id()?)
                .join("recovery.json");
            write(
                &path,
                Some(&json!({"url":format!("{}/public/runtime-connections/{}/check-in",self.config.address,self.config.runtime_id),"token":self.secret}).to_string()),
            )?;
            bail!(
                "服务已登记，本机保存失败。凭据已保存到私有恢复文件 {}，请勿重复登记",
                path.display()
            );
        }
        saved
    }
}

fn local_registration(origin: &str) -> bool {
    origin.starts_with("http://127.0.0.1:") || origin == "http://127.0.0.1"
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn discover_enabled_same_origin_servers_only() -> Result<()> {
        let rows = json!([
            {"id":"ok","name":"ECS","remoteUrl":"wss://summer.example/message","enabled":true},
            {"id":"other","remoteUrl":"wss://summer.example.evil/message","enabled":true},
            {"id":"other-port","remoteUrl":"wss://summer.example:8000/message","enabled":true},
            {"id":"disabled","remoteUrl":"wss://summer.example/message","enabled":false},
            {"id":"clear","remoteUrl":"ws://summer.example/message","enabled":true}
        ]);
        let choices = peer_servers(&rows, "https://summer.example")?;
        assert_eq!(
            choices,
            vec![json!({"id":"ok","name":"ECS","address":"wss://summer.example/message"})]
        );
        assert!(!local_registration("https://summer.example"));
        assert!(local_registration("http://127.0.0.1:8080"));
        Ok(())
    }

    #[test]
    fn saving_a_peer_does_not_bind_the_target_or_expose_its_credentials() -> Result<()> {
        let listener = std::net::TcpListener::bind("127.0.0.1:0")?;
        let dir = tempfile::tempdir()?;
        let base = dir.path().canonicalize()?.join("client");
        let mut req = Request {
            base: base.clone(),
            action: "save".into(),
            confirmed: true,
            config: serde_json::from_value(json!({
            "kind":"network","mode":"peer","role":"client","name":"desktop","peer":{
                "remoteUrl":"wss://edge.example/message","purpose":"业务预览","rules":[
                    {"name":"preview","protocol":"tcp","port":listener.local_addr()?.port().to_string()}]
            }}))?,
            ..Default::default()
        };
        let draft = req.config.clone();
        assert!(req.execute().is_err());
        req.peer_verified = true;
        req.config = draft.clone();
        req.action = "validate".into();
        req.execute()?;
        assert!(!base.exists());
        req.config = draft.clone();
        req.action = "save".into();
        req.execute()?;
        let id = req.config.id.clone();
        let profile = base.join("credentials").join(&id).join("peer.secret");
        let saved = read_json(&profile)?;
        let proof = saved["proof"].as_str().unwrap();
        assert!(proof.starts_with("p_") && proof.len() == 66);
        let args = private(&base.join("network").join(format!("{id}.json")))?;
        assert!(!args.contains(proof) && !args.contains("--manage-listen"));
        req.action = "list".into();
        let result = req.execute()?;
        assert!(!result.to_string().contains(proof));
        let row = &result["rows"][0];
        assert_eq!(row["config"]["mode"], "peer");
        assert_eq!(row["targets"], json!([]));
        req.config = serde_json::from_value(row["config"].clone())?;
        req.peer_verified = false;
        req.action = "save".into();
        req.config.peer.as_mut().unwrap().remote_url = "wss://new.example/wss".into();
        assert!(req.execute().is_err());
        req.config = serde_json::from_value(row["config"].clone())?;
        req.config.peer.as_mut().unwrap().rules[0].port = "8071".into();
        req.execute()?;
        assert_eq!(read_json(&profile)?["proof"], proof);
        assert_eq!(read_json(&profile)?["peer"]["rules"][0]["port"], "8071");
        Ok(())
    }
}
