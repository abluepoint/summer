use super::{uuid, Settings};
use crate::{origin, private};
use anyhow::{bail, ensure, Context, Result};
use serde_json::{json, Value};
use std::{
    fs::File,
    io::Read,
    path::Path,
    thread,
    time::{Duration, Instant},
};
use ureq::{
    rustls::{
        pki_types::{pem::PemObject, CertificateDer},
        ClientConfig, RootCertStore,
    },
    Agent, AgentBuilder, Response,
};

const FILES: &str = "X-Summer-Project-Files";
const REQUEST: &str = "X-Summer-File-Request";
const MAX_COMMAND: u64 = 12 * 1024 * 1024;
const MAX_RESULT: usize = 8 * 1024 * 1024;

struct Channel {
    agent: Agent,
    url: String,
    authorization: String,
    heartbeat: Option<Vec<u8>>,
}

pub fn credential(path: &Path) -> Result<String> {
    let raw = private(path)?;
    ensure!(raw.len() <= 16384, "运行时凭据文件过大");
    let text = raw.trim();
    let token = if text.starts_with('{') {
        #[derive(serde::Deserialize)]
        struct Credential {
            token: String,
        }
        serde_json::from_str::<Credential>(text)
            .map_err(|_| anyhow::anyhow!("运行时凭据格式无效"))?
            .token
    } else {
        text.to_owned()
    };
    validate_credential(&token)?;
    Ok(token)
}
pub fn validate_credential(token: &str) -> Result<()> {
    ensure!(
        token.len() == 43
            && token
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-'),
        "运行时凭据无效"
    );
    Ok(())
}

pub fn http(ca: Option<&Path>, timeout: Duration) -> Result<Agent> {
    let mut builder = AgentBuilder::new().redirects(0);
    builder = if timeout.is_zero() {
        builder
            .timeout_connect(Duration::from_secs(10))
            .timeout_read(Duration::from_secs(15))
            .timeout_write(Duration::from_secs(10))
    } else {
        builder.timeout(timeout)
    };
    if let Some(ca) = ca {
        let mut roots = RootCertStore::empty();
        for cert in CertificateDer::pem_reader_iter(File::open(ca)?) {
            roots.add(cert?)?;
        }
        ensure!(!roots.is_empty(), "未找到 CA 证书");
        // Match ureq 2.x's enabled rustls provider for a custom trust store.
        #[allow(deprecated)]
        let tls = ClientConfig::builder_with_provider(
            ureq::rustls::crypto::ring::default_provider().into(),
        )
        .with_safe_default_protocol_versions()?
        .with_root_certificates(roots)
        .with_no_client_auth();
        builder = builder.tls_config(tls.into());
    }
    Ok(builder.build())
}

impl Channel {
    fn new(s: &Settings) -> Result<Self> {
        let server = origin(s.server.as_deref().context("缺少服务地址")?)?;
        ensure!(
            server.starts_with("https://") || s.allow_loopback_http,
            "未允许环回 HTTP"
        );
        let token = credential(s.token_file.as_deref().context("缺少运行时凭据文件")?)?;
        let agent = http(s.ca_file.as_deref(), Duration::from_secs(10))?;
        let heartbeat =
            if let Some(raw) = s.local_directory.as_ref().or(s.default_file_path.as_ref()) {
                let path = Path::new(raw);
                ensure!(
                    path.is_absolute()
                        && path.is_dir()
                        && !raw.chars().any(char::is_control)
                        && raw.chars().count() <= 4096
                        && path
                            .components()
                            .collect::<std::path::PathBuf>()
                            .as_os_str()
                            == path.as_os_str()
                        && !path
                            .components()
                            .any(|p| p == std::path::Component::ParentDir),
                    "本机工作目录无效"
                );
                Some(serde_json::to_vec(&json!({"localDirectory":raw}))?)
            } else {
                None
            };
        Ok(Self {
            agent,
            url: format!(
                "{server}/api/v1/public/runtime-connections/{}/check-in",
                s.runtime_id
            ),
            authorization: format!("Bearer {token}"),
            heartbeat,
        })
    }

    fn post(&self, files: bool, work: Option<(&str, &[u8])>) -> Result<Response> {
        let mut req = self
            .agent
            .post(&self.url)
            .set("Authorization", &self.authorization);
        if files {
            req = req.set(FILES, "1");
        }
        if let Some((id, data)) = work {
            return Ok(req
                .set(REQUEST, id)
                .set("Content-Type", "application/octet-stream")
                .send_bytes(data)?);
        }
        if !files {
            if let Some(data) = &self.heartbeat {
                return Ok(req
                    .set("Content-Type", "application/json")
                    .send_bytes(data)?);
            }
        }
        Ok(req.send_bytes(&[])?)
    }

    fn step(&self, next: &mut Instant, execute: &mut impl FnMut(&[u8]) -> Value) -> Result<bool> {
        if Instant::now() >= *next {
            // App Server presence uses the bridge. Its 410 doesn't revoke file access.
            match self.post(false, None) {
                Err(e)
                    if matches!(
                        e.downcast_ref::<ureq::Error>(),
                        Some(ureq::Error::Status(410, _))
                    ) => {}
                other => ensure!(other?.status() == 204, "报到响应无效"),
            }
            *next = Instant::now() + Duration::from_secs(30);
        }
        let reply = self.post(true, None)?;
        if reply.status() == 204 {
            return Ok(false);
        }
        ensure!(
            reply.status() == 200 && reply.content_type() == "application/octet-stream",
            "文件请求无效"
        );
        let id = uuid(reply.header(REQUEST).context("缺少文件请求编号")?)?;
        let mut data = Vec::new();
        reply
            .into_reader()
            .take(MAX_COMMAND + 1)
            .read_to_end(&mut data)?;
        ensure!(data.len() as u64 <= MAX_COMMAND, "文件请求过大");
        let mut result = serde_json::to_vec(&execute(&data))?;
        if result.len() > MAX_RESULT {
            result = br#"{"error":"INVALID_REQUEST"}"#.to_vec();
        }
        // Do not replay a claimed operation if the result acknowledgement is lost.
        ensure!(
            self.post(true, Some((&id, &result)))?.status() == 204,
            "文件回执无效"
        );
        Ok(true)
    }
}

pub(super) fn serve(
    settings: &Settings,
    ready: impl FnOnce() -> Result<()>,
    mut execute: impl FnMut(&[u8]) -> Value,
) -> Result<()> {
    let channel = Channel::new(settings)?;
    ready()?;
    let mut next = Instant::now();
    let mut offline = false;
    loop {
        match channel.step(&mut next, &mut execute) {
            Ok(busy) => {
                if offline {
                    eprintln!("项目文件连接已恢复");
                    offline = false;
                }
                if busy {
                    continue;
                }
            }
            Err(e) => {
                if matches!(
                    e.downcast_ref::<ureq::Error>(),
                    Some(ureq::Error::Status(401 | 403, _))
                ) {
                    bail!("运行时凭据已失效或未获授权");
                }
                if !offline {
                    eprintln!("项目文件请求失败，稍后重试");
                    offline = true;
                }
            }
        }
        thread::sleep(Duration::from_secs(1));
    }
}
