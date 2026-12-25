//! Desktop-only P2P preferences. No key material goes into a pairing request,
//! the list response, command line, or the cache of management-pushed TOML.
use super::{peer::Rule, rules::service_name, *};
use serde::{Deserialize, Serialize};
use std::path::Path;

#[derive(Clone, Deserialize, Serialize, PartialEq)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
pub(crate) struct Options {
    pub mode: String,
    pub key_file: PathBuf,
    #[serde(default)]
    pub stun_server: String,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Visitor {
    pub relay: String,
    pub port: String,
    pub p2p: Options,
}

fn endpoint(value: &str) -> bool {
    value.rsplit_once(':').is_some_and(|(host, port)| {
        !host.is_empty()
            && host.len() <= 253
            && host
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b".-".contains(&b))
            && port
                .parse::<u16>()
                .is_ok_and(|n| n > 0 && n.to_string() == port)
    })
}

impl Options {
    pub fn validate(&self) -> Result<()> {
        ensure!(
            matches!(self.mode.as_str(), "auto" | "direct" | "relay"),
            "P2P 策略无效"
        );
        ensure!(self.key_file.is_absolute(), "请选择 P2P 配对文件");
        ensure!(
            self.stun_server.is_empty() || endpoint(&self.stun_server),
            "STUN 地址应为主机名或 IPv4 和端口"
        );
        Ok(())
    }

    pub fn key(&self) -> Result<String> {
        self.validate()?;
        let text = private(&self.key_file).context("请检查 P2P 配对文件和私有读写权限（0600）")?;
        let key = text
            .trim_end()
            .strip_prefix("p2p-v1:")
            .context("请选择 P2P 配对文件")?;
        ensure!(super::peer::valid_hex(key), "P2P 配对文件格式无效");
        Ok(key.to_owned())
    }

    fn config(&self, role: &str) -> Result<toml::Value> {
        let mut value = toml::Value::try_from(json!({
            "role": role, "mode": self.mode, "secret": self.key()?,
        }))?;
        if !self.stun_server.is_empty() {
            value.as_table_mut().context("P2P 参数无效")?.insert(
                "stun_server".into(),
                toml::Value::String(self.stun_server.clone()),
            );
        }
        Ok(value)
    }

    pub fn label(&self) -> &'static str {
        match self.mode.as_str() {
            "direct" => "仅直连",
            "relay" => "仅加密中继",
            _ => "优先直连",
        }
    }
}

pub(crate) fn check_keys(rules: &[Rule]) -> Result<()> {
    let mut seen = std::collections::HashSet::new();
    for opts in rules.iter().filter_map(|r| r.p2p.as_ref()) {
        ensure!(seen.insert(opts.key()?), "每条 P2P 规则需要独立的配对文件");
    }
    Ok(())
}

// Only services that survived approval and local rule matching can opt in.
pub(super) fn protect(
    text: &str,
    rules: &[Rule],
    blocked: &mut Vec<String>,
) -> Result<Option<String>> {
    let mut doc = text
        .parse::<toml::Value>()
        .map_err(|_| anyhow::anyhow!("转发配置无效"))?;
    let services = doc
        .get_mut("client")
        .and_then(|v| v.get_mut("services"))
        .and_then(toml::Value::as_table_mut)
        .context("缺少客户端转发规则")?;
    let mut enabled = toml::map::Map::new();
    let mut keys = std::collections::HashSet::new();
    for (id, mut service) in std::mem::take(services) {
        let protocol = service
            .get("type")
            .and_then(toml::Value::as_str)
            .unwrap_or("tcp");
        let (_, name) = service_name(&id, protocol).context("无法识别配对规则")?;
        let rule = rules
            .iter()
            .find(|r| r.name == name && r.protocol == protocol)
            .context("找不到已授权规则")?;
        if let Some(options) = &rule.p2p {
            ensure!(protocol == "tcp", "P2P 只支持 TCP 规则");
            // A removed or replaced credential must not expose a plain TCP
            // service or take the other forwarding rules offline.
            let Ok(config) = options.config("provider") else {
                blocked.push(name.to_owned());
                continue;
            };
            if !keys.insert(
                config["secret"]
                    .as_str()
                    .context("P2P 配对文件无效")?
                    .to_owned(),
            ) {
                blocked.push(name.to_owned());
                continue;
            }
            service
                .as_table_mut()
                .context("转发规则无效")?
                .insert("p2p".into(), config);
        }
        enabled.insert(id, service);
    }
    if enabled.is_empty() {
        return Ok(None);
    }
    *services = enabled;
    Ok(Some(
        toml::to_string(&doc).context("生成 P2P 转发配置失败")?,
    ))
}

impl Visitor {
    pub fn read(path: &Path) -> Result<Self> {
        let visitor: Self = serde_json::from_str(&private(path)?).context("P2P 访问配置无效")?;
        visitor.validate()?;
        Ok(visitor)
    }

    pub fn validate(&self) -> Result<()> {
        ensure!(endpoint(&self.relay), "请填写可访问的中继 TCP 地址和端口");
        ensure!(
            self.port
                .parse::<u16>()
                .is_ok_and(|p| p > 0 && p.to_string() == self.port),
            "本机访问端口应为 1 到 65535"
        );
        self.p2p.validate()
    }

    pub(super) fn run(&self, manager: &mut Manager, status: Option<&crate::Status>) -> Result<()> {
        let mut doc = toml::Value::try_from(json!({"client":{
            "remote_addr": self.relay,
            "services":{"visitor":{"local_addr":format!("127.0.0.1:{}", self.port)}}
        }}))?;
        doc["client"]["services"]["visitor"]
            .as_table_mut()
            .context("访问规则无效")?
            .insert("p2p".into(), self.p2p.config("visitor")?);
        manager.desired = json!({"mode":"client","state":"READY","toml":toml::to_string(&doc)?});
        manager.start()?;
        let mut previous = "";
        while !STOP.load(Ordering::Relaxed) {
            manager.tick()?;
            let state = if manager.child.is_none() {
                "等待恢复"
            } else {
                match fs::read_to_string(manager.directory.path().join("route")).as_deref() {
                    Ok("direct") => "最近连接 · P2P 直连",
                    Ok("relay") => "最近连接 · 加密中继",
                    Ok("listening") => "等待本机访问",
                    Ok("failed") => "最近连接失败",
                    _ => "正在连接",
                }
            };
            if let Some(st) = status.filter(|_| state != previous) {
                st.set(state)?;
                previous = state;
            }
            thread::sleep(Duration::from_millis(200));
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn missing_key_never_exposes_a_cleartext_target_or_suppresses_other_rules() -> Result<()> {
        let dir = tempfile::tempdir()?;
        let config = r#"
            [client.services.connection_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa_app_tcp]
            local_addr = "127.0.0.1:5174"
            [client.services.connection_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa_ordinary_tcp]
            local_addr = "127.0.0.1:5175"
        "#;
        let mut rules = vec![
            Rule {
                name: "app".into(),
                protocol: "tcp".into(),
                port: "5174".into(),
                p2p: Some(Options {
                    mode: "auto".into(),
                    key_file: dir.path().join("missing"),
                    stun_server: String::new(),
                }),
            },
            Rule {
                name: "ordinary".into(),
                protocol: "tcp".into(),
                port: "5175".into(),
                p2p: None,
            },
        ];
        let mut blocked = vec![];
        let protected = protect(config, &rules, &mut blocked)?.unwrap();
        assert_eq!(blocked, ["app"]);
        assert!(!protected.contains("5174"));
        assert!(protected.contains("5175"));
        rules[0].protocol = "udp".into();
        assert!(Rule::validate_all(&rules).is_err());
        Ok(())
    }

    #[test]
    fn remote_cannot_enable_p2p() {
        let desired = json!({"state":"READY", "mode":"client", "toml":
            "[client.services.app.p2p]\nrole='visitor'"});
        assert!(!valid_desired(&desired, "client"));
    }
}
