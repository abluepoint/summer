//! Automatic provisioning runs only after a separate browser consent. Never
//! return a deployment password or a newly issued runtime key to the window.
use super::*;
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
        let tenants = login.tenants();
        if self.action == "options" {
            let clients = if self.config.kind == "network" {
                let data = login.api(CLIENTS, None)?;
                data.as_array()
                    .context("客户端清单格式错误")?
                    .iter()
                    .filter(|c| c["managementUrl"].is_string())
                    .map(|c| json!({"id":c["id"],"name":c["name"],"address":c["managementUrl"]}))
                    .collect()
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
            return Ok(json!({"tenants":tenants,"clients":clients,"forwards":forwards}));
        }
        ensure!(
            self.action == "save" || self.action == "validate",
            "自动配置操作无效"
        );
        let saving = self.action == "save";
        ensure!(!saving || self.confirmed, "请确认自动配置");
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
                    login.origin.starts_with("http://127.0.0.1:")
                        || login.origin == "http://127.0.0.1",
                    "远端服务请先选择已登记的客户端"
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
