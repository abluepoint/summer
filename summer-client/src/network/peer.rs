//! A desktop peer owns its local targets. The server approves the pair and
//! supplies rule names, never a local address or an executable configuration.
use super::*;
use anyhow::bail;
use serde::{Deserialize, Serialize};
use std::{collections::HashSet, path::Path};

#[derive(Clone, Deserialize, Serialize, PartialEq)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
pub(crate) struct Peer {
    pub remote_url: String,
    pub purpose: String,
    pub rules: Vec<Rule>,
}

#[derive(Clone, Deserialize, Serialize, PartialEq)]
#[serde(deny_unknown_fields)]
pub(crate) struct Rule {
    pub name: String,
    pub protocol: String,
    pub port: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub p2p: Option<super::p2p::Options>,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Profile {
    pub id: String,
    pub name: String,
    pub peer: Peer,
    proof: String,
}

pub(crate) fn endpoint(raw: &str) -> Result<Url> {
    let url = Url::parse(raw).context("服务端连接地址无效")?;
    let path = url.path();
    ensure!(
        raw.starts_with("wss://")
            && raw.len() <= 512
            && url.host().is_some()
            && url.username().is_empty()
            && url.password().is_none()
            && url.query().is_none()
            && url.fragment().is_none()
            && url.port() != Some(0)
            && !path.contains("//")
            && path
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"/._~-".contains(&b))
            && !raw.chars().any(char::is_control)
            && !raw.contains(['\\', '@']),
        "请选择有效的 WSS 服务地址"
    );
    Ok(url)
}

pub(crate) fn origin(url: &Url) -> String {
    url.origin()
        .ascii_serialization()
        .replacen("wss://", "https://", 1)
}

impl Peer {
    pub fn validate(&self) -> Result<()> {
        endpoint(&self.remote_url)?;
        ensure!(
            !self.purpose.trim().is_empty()
                && self.purpose.encode_utf16().count() <= 500
                && !self.purpose.chars().any(char::is_control),
            "请填写 1 至 500 字的配对用途"
        );
        Rule::validate_all(&self.rules)
    }
}

impl Rule {
    pub(crate) fn validate_all(rules: &[Self]) -> Result<()> {
        let mut names = HashSet::new();
        for rule in rules {
            ensure!(
                rule.name.len() <= 48
                    && rule
                        .name
                        .as_bytes()
                        .first()
                        .is_some_and(u8::is_ascii_alphanumeric)
                    && rule.name.bytes().all(|b| b.is_ascii_lowercase()
                        || b.is_ascii_digit()
                        || b"_-".contains(&b)),
                "规则名须以小写字母或数字开头，限 48 位小写字母、数字、短横线或下划线"
            );
            if let Some(options) = &rule.p2p {
                ensure!(rule.protocol == "tcp", "P2P 只支持 TCP 规则");
                options.validate()?;
            }
            ensure!(names.insert(&rule.name), "同一配对的规则名不能重复");
            ensure!(
                matches!(rule.protocol.as_str(), "tcp" | "udp"),
                "转发协议无效"
            );
            ensure!(
                rule.port
                    .parse::<u16>()
                    .is_ok_and(|p| p > 0 && p.to_string() == rule.port),
                "本机目标端口应为 1 到 65535"
            );
        }
        Ok(())
    }
}

impl Profile {
    pub fn new(id: String, name: String, peer: Peer) -> Result<Self> {
        ensure!(!peer.rules.is_empty(), "请添加本机转发目标");
        let mut bytes = [0u8; 32];
        getrandom::getrandom(&mut bytes).map_err(|_| anyhow::anyhow!("无法生成配对凭据"))?;
        let proof = format!(
            "p_{:032x}{:032x}",
            u128::from_be_bytes(bytes[..16].try_into()?),
            u128::from_be_bytes(bytes[16..].try_into()?)
        );
        Ok(Self {
            id,
            name,
            peer,
            proof,
        })
    }

    pub fn read(path: &Path) -> Result<Self> {
        let p: Self =
            serde_json::from_str(&private(path)?).map_err(|_| anyhow::anyhow!("配对文件无效"))?;
        ensure!(
            p.id == files::uuid(&p.id)?
                && p.proof.len() == 66
                && p.proof.starts_with("p_")
                && valid_hex(&p.proof[2..]),
            "配对凭据无效"
        );
        p.peer.validate()?;
        Ok(p)
    }

    // The service key format is shared with RatholeConnections.appendRule.
    fn desired(&self, url: &Url, data: &Value) -> Result<Value> {
        let state = data["state"].as_str().context("配对状态缺失")?;
        if state != "APPROVED" {
            ensure!(
                matches!(
                    state,
                    "WAITING"
                        | "PENDING"
                        | "DISABLED"
                        | "REJECTED"
                        | "REVOKED"
                        | "EXPIRED"
                        | "DELETED"
                ),
                "配对状态无效"
            );
            return Ok(json!({"mode":"client","state":state}));
        }
        let token = data["token"]
            .as_str()
            .filter(|v| valid_hex(v))
            .context("未收到有效配对凭据")?;
        let available = data["rules"].as_array().context("服务端未返回配对规则")?;
        let host = url.host_str().context("服务端地址无效")?;
        let mut services = serde_json::Map::new();
        let mut active = vec![];
        for rule in &self.peer.rules {
            if !available
                .iter()
                .any(|r| r["name"] == rule.name && r["protocol"] == rule.protocol)
            {
                continue;
            }
            let mut key = format!("connection_{}", self.id.replace('-', ""));
            if rule.name != "default" {
                key += &format!("_{}_{}", rule.name, rule.protocol);
            }
            services.insert(key, json!({"type":rule.protocol, "local_addr":format!("127.0.0.1:{}", rule.port), "token":token}));
            active.push(&rule.name);
        }
        if services.is_empty() {
            return Ok(json!({"mode":"client","state":"NO_RULE"}));
        }
        let config = json!({"client":{
            "remote_addr":format!("{host}:{}",url.port().unwrap_or(443)),
            "transport":{"type":"websocket","websocket":{"tls":true,"path":url.path()},
                "tls":{"hostname":host.trim_matches(['[',']'])}},
            "services":services
        }});
        let toml = toml::to_string(&toml::Value::try_from(config)?)?;
        Ok(json!({"mode":"client","state":"READY","toml":toml,"activeRules":active}))
    }

    fn sync(&self, http: &ureq::Agent, api: &str, url: &Url) -> Result<Value> {
        let response = http.post(api)
            .set("Authorization", &format!("Bearer {}",self.proof))
            .set("Accept", "application/json")
            .send_json(json!({"name":self.name,"purpose":self.peer.purpose,"remoteUrl":self.peer.remote_url,
                               "action":"SYNC","includeRules":true}));
        let response = match response {
            Ok(r) if r.status() == 200 => r,
            Err(ureq::Error::Status(401 | 403, _)) => {
                return Ok(json!({"mode":"client","state":"REVOKED"}))
            }
            Err(ureq::Error::Status(400 | 404 | 409, _)) => {
                return Ok(json!({"mode":"client","state":"REJECTED"}))
            }
            _ => bail!("配对服务暂不可用"),
        };
        let value: Value = serde_json::from_reader(response.into_reader().take(1024 * 1024))?;
        ensure!(value["code"] == 10000, "配对同步失败");
        self.desired(url, &value["data"])
    }

    pub(super) fn run(&self, manager: &mut Manager, status: Option<&crate::Status>) -> Result<()> {
        let url = endpoint(&self.peer.remote_url)?;
        let api = format!("{}/api/v1/public/rathole-pairing/{}", origin(&url), self.id);
        let http = files::http(None, Duration::from_secs(8))?;
        let mut previous = (String::new(), Vec::new());
        while !STOP.load(Ordering::Relaxed) {
            manager.tick()?;
            let state = match self.sync(&http, &api, &url) {
                Ok(d) => {
                    manager.apply(1, d)?;
                    manager.state()
                }
                // A transient outage leaves an already approved forwarding process running.
                Err(_) => "配对同步中断",
            };
            let mut active: Vec<String> = if manager.child.is_some() {
                serde_json::from_value(manager.desired["activeRules"].clone())?
            } else {
                vec![]
            };
            active.retain(|name| !manager.blocked.contains(name));
            if let Some(st) = status.filter(|_| state != previous.0 || active != previous.1) {
                st.publish_status(state, false, Some(&active))?;
            }
            previous = (state.into(), active);
            for _ in 0..25 {
                if STOP.load(Ordering::Relaxed) {
                    break;
                }
                thread::sleep(Duration::from_millis(200));
            }
        }
        Ok(())
    }
}

pub(super) fn valid_hex(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
}

#[cfg(test)]
mod tests {
    use super::*;

    pub(crate) fn fixture() -> Peer {
        Peer {
            remote_url: "wss://edge.example:8443/message".into(),
            purpose: "开发页面".into(),
            rules: vec![
                Rule {
                    p2p: None,
                    name: "preview".into(),
                    protocol: "tcp".into(),
                    port: "5174".into(),
                },
                Rule {
                    p2p: None,
                    name: "second".into(),
                    protocol: "udp".into(),
                    port: "9101".into(),
                },
            ],
        }
    }

    #[test]
    fn only_local_targets_on_approved_matching_rules() -> Result<()> {
        let id = "12345678-9abc-4def-8012-123456789abc";
        let profile = Profile::new(id.into(), "test".into(), fixture())?;
        let url = endpoint(&profile.peer.remote_url)?;
        assert_eq!(origin(&url), "https://edge.example:8443");
        let mut result = json!({"state":"APPROVED","token":"a".repeat(64),"rules":[
            {"name":"preview","protocol":"tcp","address":"example.org:22"},
            {"name":"second","protocol":"tcp"}, {"name":"unknown","protocol":"tcp"}]});
        let d = profile.desired(&url, &result)?;
        assert_eq!(d["activeRules"], json!(["preview"]));
        let config = d["toml"].as_str().unwrap().parse::<toml::Value>()?;
        assert_eq!(
            config["client"]["remote_addr"].as_str(),
            Some("edge.example:8443")
        );
        let services = config["client"]["services"].as_table().unwrap();
        assert_eq!(services.len(), 1);
        let rule = &services["connection_123456789abc4def8012123456789abc_preview_tcp"];
        assert_eq!(rule["local_addr"].as_str(), Some("127.0.0.1:5174"));
        assert_eq!(rule["type"].as_str(), Some("tcp"));
        assert!(!config.to_string().contains(&profile.proof));
        result["rules"] = json!([]);
        assert_eq!(profile.desired(&url, &result)?["state"], "NO_RULE");
        result["token"] = json!("invalid");
        assert!(profile.desired(&url, &result).is_err());
        for state in [
            "PENDING", "REJECTED", "REVOKED", "DISABLED", "EXPIRED", "DELETED",
        ] {
            result["state"] = json!(state);
            let blocked = profile.desired(&url, &result)?;
            assert_eq!(blocked["state"], state);
            assert!(blocked["toml"].is_null());
        }
        Ok(())
    }

    #[test]
    fn reject_invalid_destinations_and_duplicates() {
        for raw in [
            "ws://edge.example/",
            "wss://user@edge.example/a",
            "wss://edge.example/a?b=c",
            "https://edge.example/",
            "wss://edge.example/a#b",
            "wss://edge.example:0/a",
        ] {
            assert!(endpoint(raw).is_err());
        }
        for port in ["0", "65536", "::1", "127.0.0.1:5174", ""] {
            let mut p = fixture();
            p.rules[0].port = port.to_owned();
            assert!(p.validate().is_err());
        }
        for name in ["preview", "Bad", "a/b", "_ab", ""] {
            let mut p = fixture();
            p.rules[1].name = name.to_owned();
            assert!(p.validate().is_err());
        }
    }
}
