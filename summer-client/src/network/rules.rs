//! Local targets for a management-pushed client. The authenticated push remains
//! authoritative for the server, pairing, permitted services and their tokens.
use super::peer::Rule;
use anyhow::{Context, Result};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::sync::LazyLock;
use toml::Value;

#[derive(Clone, Deserialize, Serialize, PartialEq)]
#[serde(deny_unknown_fields)]
pub(crate) struct LocalRules {
    pub server: String,
    pub scope: String,
    pub rules: Vec<Rule>,
}

pub(crate) fn service_name<'a>(key: &'a str, protocol: &str) -> Option<(&'a str, &'a str)> {
    static SERVICE: LazyLock<regex::Regex> = LazyLock::new(|| {
        regex::Regex::new(r"^connection_([0-9a-f]{32})(?:_([a-z0-9][a-z0-9_-]{0,47})_(tcp|udp))?$")
            .unwrap()
    });
    let parts = SERVICE.captures(key)?;
    if !matches!(protocol, "tcp" | "udp") || parts.get(3).is_some_and(|p| p.as_str() != protocol) {
        return None;
    }
    Some((
        parts.get(1)?.as_str(),
        parts.get(2).map_or("default", |m| m.as_str()),
    ))
}

impl LocalRules {
    pub fn from_toml(text: &str) -> Option<Self> {
        Self::from_client(text.parse::<Value>().ok()?.get("client")?)
    }

    fn from_client(client: &Value) -> Option<Self> {
        let server = client.get("remote_addr")?.as_str()?;
        let (host, port) = server.rsplit_once(':')?;
        if host.is_empty()
            || !host
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b".-:[]".contains(&b))
            || port.parse::<u16>().ok()? == 0
        {
            return None;
        }
        let mut pair = None;
        let mut rules = Vec::new();
        for (key, service) in client.get("services")?.as_table()? {
            let protocol = service.get("type").and_then(Value::as_str).unwrap_or("tcp");
            let (id, name) = service_name(key, protocol)?;
            if pair.replace(id).is_some_and(|previous| previous != id) {
                return None;
            }
            let port = service
                .get("local_addr")?
                .as_str()?
                .strip_prefix("127.0.0.1:")?;
            rules.push(Rule {
                p2p: None,
                name: name.into(),
                protocol: protocol.into(),
                port: port.into(),
            });
        }
        Rule::validate_all(&rules).ok()?;
        // A change of endpoint or pairing must never transfer the user's targets.
        let binding = serde_json::to_vec(&(server, pair?, client.get("transport"))).ok()?;
        Some(Self {
            server: server.into(),
            scope: format!("{:x}", Sha256::digest(binding)),
            rules,
        })
    }

    pub fn matches(&self, other: &Self) -> bool {
        self.server == other.server && self.scope == other.scope
    }

    pub fn contains(&self, rule: &Rule) -> bool {
        self.rules
            .iter()
            .any(|r| r.name == rule.name && r.protocol == rule.protocol)
    }

    pub fn resolve(&self, text: &str) -> Result<Option<String>> {
        let mut doc = text
            .parse::<Value>()
            .map_err(|_| anyhow::anyhow!("转发配置格式无效"))?;
        let Some(client) = doc.get_mut("client") else {
            return Ok(None);
        };
        if !Self::from_client(client).is_some_and(|source| self.matches(&source)) {
            return Ok(None);
        }
        let services = client
            .get_mut("services")
            .and_then(Value::as_table_mut)
            .context("缺少转发规则")?;
        let mut enabled = toml::map::Map::new();
        for (key, service) in std::mem::take(services) {
            let protocol = service.get("type").and_then(Value::as_str).unwrap_or("tcp");
            let (_, name) = service_name(&key, protocol).context("无法识别转发规则")?;
            if let Some(rule) = self
                .rules
                .iter()
                .find(|r| r.name == name && r.protocol == protocol)
            {
                let mut selected = service;
                selected["local_addr"] = Value::String(format!("127.0.0.1:{}", rule.port));
                enabled.insert(key, selected);
            }
        }
        if enabled.is_empty() {
            return Ok(None);
        }
        *services = enabled;
        Ok(Some(toml::to_string(&doc).context("无法生成转发配置")?))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const CONFIG: &str = r#"
        [client]
        remote_addr = "edge.example:443"
        [client.transport]
        type = "websocket"
        [client.transport.websocket]
        tls = true
        path = "/message"
        [client.services.connection_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa_preview_tcp]
        type = "tcp"
        token = "first"
        local_addr = "127.0.0.1:5174"
        [client.services.connection_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa_telemetry_udp]
        type = "udp"
        token = "second"
        local_addr = "127.0.0.1:9900"
    "#;

    #[test]
    fn keep_only_authorized_targets_for_the_original_pair() -> Result<()> {
        let mut local = LocalRules::from_toml(CONFIG).unwrap();
        assert_eq!(local.rules.len(), 2);
        local.rules.retain(|r| r.name == "preview");
        local.rules[0].port = "8000".into();
        local.rules.push(Rule {
            p2p: None,
            name: "new".into(),
            protocol: "tcp".into(),
            port: "8001".into(),
        });
        let update = CONFIG.replace("first", "rotated").replace("5174", "5175");
        let text = local.resolve(&update)?.unwrap();
        let doc = text.parse::<Value>()?;
        let services = doc["client"]["services"].as_table().unwrap();
        assert_eq!(services.len(), 1);
        let preview = &services["connection_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa_preview_tcp"];
        assert_eq!(preview["local_addr"].as_str(), Some("127.0.0.1:8000"));
        assert_eq!(preview["token"].as_str(), Some("rotated"));
        assert_eq!(
            doc["client"]["transport"]["websocket"]["path"].as_str(),
            Some("/message")
        );
        assert!(local.resolve(&CONFIG.replace("aaaa", "bbbb"))?.is_none());
        assert!(local
            .resolve(&CONFIG.replace("edge.example", "other.example"))?
            .is_none());
        assert!(local
            .resolve(&CONFIG.replace("/message", "/other"))?
            .is_none());
        assert!(local
            .resolve(&CONFIG.replace("preview_tcp", "different_tcp"))?
            .is_none());
        local.rules[0].protocol = "udp".into();
        assert!(local.resolve(CONFIG)?.is_none());
        local.rules.clear();
        assert!(local.resolve(CONFIG)?.is_none());
        Ok(())
    }
}
