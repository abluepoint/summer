//! Native authorization-code flow. Only the browser handles credentials and MFA.
use crate::Config;
use anyhow::{bail, ensure, Context, Result};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::{
    io::{Read, Write},
    net::{SocketAddr, TcpListener, TcpStream},
    process::{Command, Stdio},
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};
use ureq::Agent;
use url::Url;

const CLIENT: &str = "summer-desktop";
const SCOPE: &str =
    "enterprise.agent-execution.run platform.capabilities.read platform.capabilities.write";
const CALLBACK: &str = "/oauth2/callback";
const LOGIN_TIMEOUT: Duration = Duration::from_secs(180);
const EARLY: u64 = 60;

#[derive(Debug)]
pub struct LoginRequired;

impl std::fmt::Display for LoginRequired {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("请使用系统浏览器重新登录 Summer")
    }
}
impl std::error::Error for LoginRequired {}

fn now() -> Result<u64> {
    Ok(SystemTime::now().duration_since(UNIX_EPOCH)?.as_secs())
}
fn nonce() -> Result<String> {
    let mut bytes = [0; 32];
    getrandom::getrandom(&mut bytes).map_err(|_| anyhow::anyhow!("无法生成登录随机数"))?;
    Ok(URL_SAFE_NO_PAD.encode(bytes))
}
fn challenge(verifier: &str) -> String {
    URL_SAFE_NO_PAD.encode(Sha256::digest(verifier.as_bytes()))
}

// Include the exact origin and private profile in the key. Changing the server in a
// downloaded config must never forward a previous login to the new origin.
fn key(cfg: &Config) -> Result<String> {
    let binding = (
        &cfg.server,
        &cfg.tenant_id,
        &cfg.project_id,
        &cfg.runtime_id,
        &cfg.profile,
    );
    Ok(format!(
        "{:x}",
        Sha256::digest(serde_json::to_vec(&binding)?)
    ))
}
#[derive(Serialize, Deserialize)]
pub struct Tokens {
    access_token: String,
    refresh_token: String,
    expires_at: u64,
}
#[derive(Deserialize)]
struct Reply {
    access_token: String,
    refresh_token: String,
    expires_in: u64,
    token_type: String,
    scope: String,
}

#[cfg(target_os = "macos")]
mod store {
    use super::*;
    use security_framework::passwords::{
        delete_generic_password, get_generic_password, set_generic_password,
    };
    const SERVICE: &str = "com.abluepoint.summer-client.oauth";
    pub fn load(cfg: &Config) -> Result<Option<Tokens>> {
        match get_generic_password(SERVICE, &key(cfg)?) {
            Ok(bytes) => Ok(Some(serde_json::from_slice(&bytes)?)),
            Err(error) if error.code() == -25300 => Ok(None),
            Err(error) => Err(error.into()),
        }
    }
    pub fn save(cfg: &Config, tokens: &Tokens) -> Result<()> {
        set_generic_password(SERVICE, &key(cfg)?, &serde_json::to_vec(tokens)?)?;
        Ok(())
    }
    pub fn clear(cfg: &Config) -> Result<()> {
        match delete_generic_password(SERVICE, &key(cfg)?) {
            Ok(()) => Ok(()),
            Err(error) if error.code() == -25300 => Ok(()),
            Err(error) => Err(error.into()),
        }
    }
}

#[cfg(not(target_os = "macos"))]
mod store {
    use super::*;
    fn path(cfg: &Config) -> Result<std::path::PathBuf> {
        Ok(cfg
            .profile
            .with_file_name(format!(".oauth-{}.json", key(cfg)?)))
    }
    pub fn load(cfg: &Config) -> Result<Option<Tokens>> {
        let path = path(cfg)?;
        if !path.try_exists()? {
            return Ok(None);
        }
        Ok(Some(serde_json::from_str(&crate::private(&path)?)?))
    }
    pub fn save(cfg: &Config, tokens: &Tokens) -> Result<()> {
        let dest = path(cfg)?;
        let mut file = tempfile::NamedTempFile::new_in(dest.parent().unwrap())?;
        serde_json::to_writer(file.as_file_mut(), tokens)?;
        file.as_file_mut().sync_all()?;
        file.persist(dest)?;
        Ok(())
    }
    pub fn clear(cfg: &Config) -> Result<()> {
        match std::fs::remove_file(path(cfg)?) {
            Err(e) if e.kind() != std::io::ErrorKind::NotFound => Err(e.into()),
            _ => Ok(()),
        }
    }
}

fn agent() -> Agent {
    ureq::AgentBuilder::new()
        .redirects(0)
        .timeout(Duration::from_secs(25))
        .build()
}

fn exchange(cfg: &Config, form: &[(&str, &str)], refresh: bool) -> Result<Tokens> {
    let start = now()?;
    let result = agent()
        .post(&format!("{}/oauth2/token", cfg.server))
        .set("Accept", "application/json")
        .send_form(form);
    let response = match result {
        Ok(r) if r.status() == 200 => r,
        Err(ureq::Error::Status(status, r)) => {
            let error =
                serde_json::from_reader::<_, serde_json::Value>(r.into_reader().take(8192)).ok();
            if refresh && error.as_ref().and_then(|e| e["error"].as_str()) == Some("invalid_grant")
            {
                store::clear(cfg)?;
                return Err(LoginRequired.into());
            }
            bail!("Summer 授权失败（HTTP {status}），请核对服务版本和授权范围");
        }
        _ => bail!("无法连接 Summer 授权服务，请检查网络和服务器地址"),
    };
    let reply: Reply = serde_json::from_reader(response.into_reader().take(128 * 1024))
        .context("授权服务未返回完整的桌面凭据")?;
    ensure!(
        reply.token_type.eq_ignore_ascii_case("Bearer")
            && reply.expires_in > 0
            && reply.expires_in <= 86400
            && !reply.refresh_token.is_empty()
            && !reply.access_token.is_empty()
            && reply
                .access_token
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"-_.".contains(&b)),
        "授权服务返回的令牌格式错误"
    );
    ensure!(
        SCOPE
            .split_whitespace()
            .all(|s| reply.scope.split_whitespace().any(|a| a == s)),
        "同步所需的权限没有全部授予，请重新登录"
    );
    Ok(Tokens {
        access_token: reply.access_token,
        refresh_token: reply.refresh_token,
        expires_at: start + reply.expires_in,
    })
}

fn revoke(cfg: &Config, token: &str) -> Result<()> {
    let reply = agent()
        .post(&format!("{}/oauth2/revoke", cfg.server))
        .send_form(&[
            ("client_id", CLIENT),
            ("token", token),
            ("token_type_hint", "refresh_token"),
        ])
        .map_err(|_| anyhow::anyhow!("无法撤销桌面授权，请检查网络并重试"))?;
    ensure!(reply.status() == 200, "服务端没有确认退出登录");
    Ok(())
}

impl Tokens {
    pub fn load(cfg: &Config) -> Result<Self> {
        store::load(cfg)?.ok_or_else(|| LoginRequired.into())
    }

    pub fn access(&mut self, cfg: &Config, force: bool) -> Result<&str> {
        if force || self.expires_at <= now()? + EARLY {
            let next = exchange(
                cfg,
                &[
                    ("grant_type", "refresh_token"),
                    ("client_id", CLIENT),
                    ("refresh_token", &self.refresh_token),
                ],
                true,
            )?;
            if let Err(e) = store::save(cfg, &next) {
                let _ = revoke(cfg, &next.refresh_token);
                return Err(e.context("无法保存更新后的授权，请重新登录"));
            }
            *self = next;
        }
        Ok(&self.access_token)
    }
}

enum Callback {
    Ignore,
    Denied,
    Code(String),
}
fn callback(raw: &str, addr: SocketAddr, state: &str) -> Callback {
    let mut lines = raw.split("\r\n");
    let Some(target) = lines
        .next()
        .and_then(|s| s.strip_prefix("GET "))
        .and_then(|s| s.strip_suffix(" HTTP/1.1"))
    else {
        return Callback::Ignore;
    };
    let mut hosts = lines
        .filter_map(|s| s.split_once(':'))
        .filter(|(k, _)| k.eq_ignore_ascii_case("host"));
    if hosts.next().map(|(_, s)| s.trim()) != Some(addr.to_string().as_str())
        || hosts.next().is_some()
    {
        return Callback::Ignore;
    }
    let Some((path, query)) = target.split_once('?') else {
        return Callback::Ignore;
    };
    if path != CALLBACK || query.contains('#') {
        return Callback::Ignore;
    }
    let params: Vec<_> = url::form_urlencoded::parse(query.as_bytes()).collect();
    let values = |k: &str| {
        params
            .iter()
            .filter(|(key, _)| *key == k)
            .map(|(_, v)| v.as_ref())
            .collect::<Vec<_>>()
    };
    if values("state") != [state] {
        return Callback::Ignore;
    }
    match (values("code").as_slice(), values("error").len()) {
        ([code], 0) if !code.is_empty() => Callback::Code(code.to_string()),
        ([], 1) => Callback::Denied,
        _ => Callback::Ignore,
    }
}
fn receive(stream: &mut TcpStream, addr: SocketAddr, state: &str) -> Result<Callback> {
    stream.set_read_timeout(Some(Duration::from_secs(2)))?;
    let mut data = Vec::new();
    let mut buf = [0; 2048];
    let limit = Instant::now() + Duration::from_secs(2);
    while data.len() < 16384 && Instant::now() < limit {
        let n = stream.read(&mut buf)?;
        if n == 0 {
            break;
        }
        data.extend_from_slice(&buf[..n]);
        if data.windows(4).any(|s| s == b"\r\n\r\n") {
            return Ok(callback(std::str::from_utf8(&data)?, addr, state));
        }
    }
    Ok(Callback::Ignore)
}
fn finish(stream: &mut TcpStream, status: &str, message: &str) {
    let _ = stream.set_write_timeout(Some(Duration::from_secs(2)));
    let _=write!(stream,"HTTP/1.1 {status}\r\nContent-Type: text/plain; charset=UTF-8\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nContent-Security-Policy: default-src 'none'; frame-ancestors 'none'\r\nConnection: close\r\n\r\n{message}");
}

fn browser(url: &Url) -> Result<()> {
    let opener = if cfg!(target_os = "macos") {
        "/usr/bin/open"
    } else {
        "xdg-open"
    };
    let mut process = Command::new(opener)
        .arg(url.as_str())
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .context("无法打开系统浏览器")?;
    std::thread::spawn(move || {
        let _ = process.wait();
    });
    Ok(())
}

pub fn login(cfg: &Config) -> Result<()> {
    ensure!(
        cfg.token_file.is_none(),
        "当前配置使用外部凭据。切换到浏览器登录请先移除 tokenFile 和 sessionCookie"
    );
    let listener = TcpListener::bind("127.0.0.1:0")?;
    listener.set_nonblocking(true)?;
    let addr = listener.local_addr()?;
    let redirect = format!("http://{addr}{CALLBACK}");
    let state = nonce()?;
    let verifier = nonce()?;
    let mut url = Url::parse(&format!("{}/oauth2/authorize", cfg.server))?;
    url.query_pairs_mut().extend_pairs([
        ("response_type", "code"),
        ("client_id", CLIENT),
        ("scope", SCOPE),
        ("redirect_uri", &redirect),
        ("state", &state),
        ("code_challenge", &challenge(&verifier)),
        ("code_challenge_method", "S256"),
    ]);
    println!("请在系统浏览器完成 Summer 授权（3 分钟内）");
    browser(&url)?;
    let deadline = Instant::now() + LOGIN_TIMEOUT;
    while Instant::now() < deadline {
        let (mut stream, peer) = match listener.accept() {
            Ok(conn) => conn,
            Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                std::thread::sleep(Duration::from_millis(70));
                continue;
            }
            Err(err) => return Err(err.into()),
        };
        if !peer.ip().is_loopback() {
            continue;
        }
        let code = match receive(&mut stream, addr, &state).unwrap_or(Callback::Ignore) {
            Callback::Ignore => {
                finish(&mut stream, "400 Bad Request", "无效的回调");
                continue;
            }
            Callback::Denied => {
                finish(
                    &mut stream,
                    "403 Forbidden",
                    "未授予访问权限，可以关闭窗口。",
                );
                bail!("用户取消或服务端拒绝了授权");
            }
            Callback::Code(code) => code,
        };
        drop(listener);
        let result = (|| -> Result<()> {
            let old = store::load(cfg)?;
            let new = exchange(
                cfg,
                &[
                    ("grant_type", "authorization_code"),
                    ("client_id", CLIENT),
                    ("code", &code),
                    ("redirect_uri", &redirect),
                    ("code_verifier", &verifier),
                ],
                false,
            )?;
            let check = crate::remote::Remote::check_login(cfg, &new.access_token)
                .and_then(|_| store::save(cfg, &new));
            if let Err(error) = check {
                let _ = revoke(cfg, &new.refresh_token);
                return Err(error);
            }
            if let Some(old) = old {
                if revoke(cfg, &old.refresh_token).is_err() {
                    eprintln!("旧授权撤销未确认");
                }
            }
            Ok(())
        })();
        if result.is_ok() {
            finish(
                &mut stream,
                "200 OK",
                "Summer Client 已登录。可以关闭这个标签页。",
            );
            println!("已登录 Summer，项目映射已验证。");
        } else {
            finish(
                &mut stream,
                "403 Forbidden",
                "未完成登录。请返回 Summer Client 查看原因。",
            );
        }
        return result;
    }
    bail!("等待浏览器授权超时，请重新登录")
}
pub fn logout(cfg: &Config) -> Result<()> {
    ensure!(cfg.token_file.is_none(), "外部凭据由提供者管理");
    if let Some(tokens) = store::load(cfg)? {
        revoke(cfg, &tokens.refresh_token)?;
        store::clear(cfg)?;
    }
    println!("已退出此项目的桌面登录。");
    Ok(())
}
pub fn status(cfg: &Config) -> Result<()> {
    if cfg.token_file.is_some() {
        println!("使用外部凭据");
    } else if let Some(token) = store::load(cfg)? {
        println!(
            "已保存桌面授权，访问令牌剩余 {} 秒",
            token.expires_at.saturating_sub(now()?)
        );
    } else {
        println!("未登录");
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn s256_and_random_verifiers() {
        assert_eq!(
            challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        );
        assert_eq!(nonce().unwrap().len(), 43);
        assert_ne!(nonce().unwrap(), nonce().unwrap());
    }

    #[test]
    fn callback_is_bound_to_this_listener_and_single_state() {
        let addr: SocketAddr = "127.0.0.1:23456".parse().unwrap();
        let parse = |target: &str, host: &str| {
            callback(
                &format!("GET {target} HTTP/1.1\r\nHost: {host}\r\n\r\n"),
                addr,
                "one",
            )
        };
        let url = "/oauth2/callback?state=one&code=two";
        let host = addr.to_string();
        assert!(matches!(parse(url,&host),Callback::Code(c) if c=="two"));
        assert!(matches!(
            parse("/oauth2/callback?state=one&error=access_denied", &host),
            Callback::Denied
        ));
        for wrong in [
            "/other?state=one&code=two",
            "/oauth2/callback?state=other&code=x",
            "/oauth2/callback?state=one&state=one&code=x",
            "/oauth2/callback?state=one&code=x&code=y",
            "/oauth2/callback?code=x",
            "/oauth2/callback?state=one&error=bad&code=x",
        ] {
            assert!(matches!(parse(wrong, &host), Callback::Ignore));
        }
        assert!(matches!(parse(url, "example.com:23456"), Callback::Ignore));
    }

    #[test]
    fn server_or_project_change_cannot_reuse_tokens() {
        let mut cfg: Config = serde_json::from_value(serde_json::json!({
            "server":"https://summer.example","enterpriseId":"company","projectId":"project",
            "runtimeId":"runtime","repositoryId":"repo","localDirectory":"/private/tmp/example",
            "repositoryDirectory":"demo","mode":"both"
        }))
        .unwrap();
        let original = key(&cfg).unwrap();
        cfg.server = "https://other.example".into();
        assert_ne!(key(&cfg).unwrap(), original);
        cfg.server = "https://summer.example".into();
        cfg.project_id = "other".into();
        assert_ne!(key(&cfg).unwrap(), original);
    }
}
