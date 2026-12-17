//! The same managed file API as the web client. No storage keys or runtime tokens.
use crate::{
    local,
    oauth::{Account, LoginRequired, Tokens},
    private, Config,
};
use anyhow::{ensure, Context, Result};
use serde::Deserialize;
use serde_json::Value;
use std::cell::RefCell;
use std::{
    collections::{BTreeMap, BTreeSet},
    fs::File,
    io::{Read, Seek, SeekFrom, Write},
    time::Duration,
};
use ureq::{Agent, AgentBuilder, Request, Response};

pub const CHUNK: usize = 2 * 1024 * 1024;
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Entry {
    name: String,
    folder: bool,
    size: u64,
    #[serde(default)]
    identity_document: bool,
}
#[derive(Clone)]
pub struct Object {
    pub key: String,
    pub size: u64,
    pub version: u32,
}

enum Auth {
    External(String),
    Login {
        account: Account,
        tokens: RefCell<Tokens>,
        _lock: File,
    },
}

pub struct Remote<'a> {
    cfg: &'a Config,
    agent: Agent,
    auth: Auth,
    csrf: Option<(String, String)>,
    dirs: BTreeSet<String>,
}
fn data(reply: Response) -> Result<Value> {
    let envelope: Value = reply.into_json()?;
    ensure!(
        envelope["code"] == 10000,
        "Summer 请求失败，返回码 {}",
        envelope["code"]
    );
    Ok(envelope["data"].clone())
}
fn join(parent: &str, name: &str) -> String {
    if parent.is_empty() {
        name.to_owned()
    } else {
        format!("{parent}/{name}")
    }
}

impl<'a> Remote<'a> {
    pub fn connect(cfg: &'a Config, owner: &mut Option<String>) -> Result<Self> {
        let Some(path) = &cfg.token_file else {
            let account = Account::new(&cfg.server)?;
            let lock = account.lock()?;
            let tokens = Tokens::load(&account)?;
            let user = tokens.username()?;
            if owner.as_ref().is_some_and(|previous| *previous != user) {
                return Err(LoginRequired.into());
            }
            *owner = Some(user);
            return Self::authenticated(
                cfg,
                Auth::Login {
                    account,
                    tokens: RefCell::new(tokens),
                    _lock: lock,
                },
            );
        };
        let token = private(path)?;
        let token = token.trim();
        ensure!(
            !token.is_empty()
                && token
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b"-_+/=.".contains(&b)),
            "无效凭据"
        );
        let auth = if cfg.session_cookie {
            format!("JSESSIONID={token}")
        } else {
            format!("Bearer {token}")
        };
        Self::authenticated(cfg, Auth::External(auth))
    }

    fn authenticated(cfg: &'a Config, auth: Auth) -> Result<Self> {
        let mut site = Self {
            cfg,
            agent: AgentBuilder::new()
                .redirects(0)
                .timeout(Duration::from_secs(60))
                .build(),
            auth,
            csrf: None,
            dirs: BTreeSet::new(),
        };
        if cfg.session_cookie {
            let csrf: Value = site
                .execute_request(site.request("GET", "/csrf"), None)?
                .into_json()?;
            let name = csrf["headerName"].as_str().context("缺少 CSRF 标头")?;
            ensure!(
                name.eq_ignore_ascii_case("X-CSRF-TOKEN")
                    || name.eq_ignore_ascii_case("X-XSRF-TOKEN"),
                "CSRF 标头错误"
            );
            site.csrf = Some((
                name.into(),
                csrf["token"].as_str().context("缺少 CSRF 令牌")?.into(),
            ));
        }
        // Fail closed if the selected project was moved or rebound on the server.
        let route = format!(
            "/api/v1/enterprises/{}/agent-executions/projects/{}/files/mapping",
            cfg.tenant_id, cfg.project_id
        );
        let p = data(site.execute_request(site.request("GET", &route), None)?)?;
        ensure!(
            p["id"] == cfg.project_id
                && p["runtimeId"] == cfg.runtime_id
                && p["localDirectory"].as_str() == cfg.local_directory.to_str()
                && p["repositoryId"] == cfg.repository_id
                && p["repositoryDirectory"] == cfg.repository_directory,
            "当前账号的项目、运行时或目录映射不一致，已停止同步"
        );
        Ok(site)
    }

    fn request(&self, method: &str, path: &str) -> Request {
        let mut request = self
            .agent
            .request(method, &format!("{}{path}", self.cfg.server))
            .set("Accept", "application/json, application/octet-stream");
        if method == "POST" {
            if let Some((name, value)) = &self.csrf {
                request = request.set(name, value);
            }
        }
        request
    }
    fn execute_request(&self, request: Request, body: Option<&[u8]>) -> Result<Response> {
        let run = |req: Request| match body {
            Some(bytes) => req.send_bytes(bytes),
            None => req.call(),
        };
        if let Auth::External(value) = &self.auth {
            let header = if self.cfg.session_cookie {
                "Cookie"
            } else {
                "Authorization"
            };
            return Ok(run(request.set(header, value))?);
        }
        let Auth::Login {
            tokens, account, ..
        } = &self.auth
        else {
            unreachable!()
        };
        let mut tokens = tokens.borrow_mut();
        let authorized = |value: &str| {
            request
                .clone()
                .set("Authorization", &format!("Bearer {value}"))
        };
        match run(authorized(tokens.access(account, false)?)) {
            Err(ureq::Error::Status(401, _)) => {
                let fresh = tokens.access(account, true)?;
                // Never replay a write automatically. The next pass probes the confirmed upload offset.
                ensure!(body.is_none(), "授权已更新，请重试同步以确认写入进度");
                Ok(run(authorized(fresh))?)
            }
            result => Ok(result?),
        }
    }

    fn api(&self, method: &str, action: &str) -> Request {
        self.request(
            method,
            &format!("/api/v1/platform/files/{}/{action}", self.cfg.repository_id),
        )
    }
    fn key(&self, path: &str) -> String {
        join(&self.cfg.repository_directory, path)
    }
    pub fn list(&mut self) -> Result<BTreeMap<String, Object>> {
        let mut folders = vec![String::new()];
        let mut objects = BTreeMap::new();
        while let Some(path) = folders.pop() {
            ensure!(
                path.len() <= 1024 && path.matches('/').count() < 32,
                "云端目录超限"
            );
            self.dirs.insert(path.clone());
            let folder = if path.is_empty() {
                self.cfg.repository_directory.clone()
            } else {
                self.key(&path)
            };
            let rows: Vec<Entry> = serde_json::from_value(data(
                self.execute_request(self.api("GET", "entries").query("folder", &folder), None)?,
            )?)?;
            for row in rows {
                if row.identity_document || !local::include(&row.name, &self.cfg.exclude) {
                    continue;
                }
                if row.folder {
                    folders.push(join(&path, &row.name));
                    continue;
                }
                let (name, version) = split_version(&row.name);
                if !local::include(name, &self.cfg.exclude) {
                    continue;
                }
                let key = join(&path, name);
                let object = Object {
                    key: join(&path, &row.name),
                    size: row.size,
                    version,
                };
                let active = objects.entry(key).or_insert_with(|| object.clone());
                if active.version < version {
                    *active = object;
                }
            }
        }
        Ok(objects)
    }
    fn download(&self, key: &str) -> Request {
        self.api("GET", "download").query("key", &self.key(key))
    }
    pub fn hash(&self, key: &str) -> Result<String> {
        let response =
            self.execute_request(self.download(key).query("digestOnly", "true"), None)?;
        let hash = response
            .header("X-Summer-SHA256")
            .context("服务端未提供文件摘要，请核对版本")?;
        ensure!(
            response.status() == 204
                && hash.len() == 64
                && hash.bytes().all(|b| b.is_ascii_hexdigit()),
            "文件摘要无效"
        );
        Ok(hash.to_ascii_lowercase())
    }
    pub fn fetch(&self, obj: &Object, hash: &str) -> Result<File> {
        let response = self.execute_request(self.download(&obj.key), None)?;
        ensure!(response.status() == 200, "文件下载失败");
        let mut file = tempfile::tempfile()?;
        let digest = local::copy_hash(
            response.into_reader().take(obj.size.saturating_add(1)),
            &mut file,
        )?;
        ensure!(
            file.metadata()?.len() == obj.size && digest == hash,
            "云端文件已变化，请重试"
        );
        Ok(file)
    }
    fn ensure_folder(&mut self, parent: &str) -> Result<()> {
        let mut relative = String::new();
        for name in parent.split('/').filter(|part| !part.is_empty()) {
            let child = join(&relative, name);
            if !self.dirs.contains(&child) {
                let directory = if relative.is_empty() {
                    self.cfg.repository_directory.clone()
                } else {
                    self.key(&relative)
                };
                let result = data(
                    self.execute_request(
                        self.api("POST", "folders")
                            .query("folder", &directory)
                            .query("name", name),
                        Some(&[]),
                    )?,
                )?;
                ensure!(result["created"] == true, "无法创建存储库子目录");
                self.dirs.insert(child.clone());
            }
            relative = child;
        }
        Ok(())
    }

    pub fn send(&mut self, key: &str, file: &mut File, hash: &str, id: &str) -> Result<()> {
        let (parent, name) = key.rsplit_once('/').unwrap_or(("", key));
        ensure!(
            local::safe(name) && self.key(key).len() <= 1024,
            "文件名或版本路径过长"
        );
        self.ensure_folder(parent)?;
        let size = file.metadata()?.len();
        let folder = if parent.is_empty() {
            self.cfg.repository_directory.clone()
        } else {
            self.key(parent)
        };
        let boundary = format!("summer-{id}");
        let mut offset = None;
        loop {
            let mut request = self
                .api("POST", "upload")
                .query("folder", &folder)
                .query("uploadId", id)
                .query("size", &size.to_string())
                .set(
                    "Content-Type",
                    &format!("multipart/form-data; boundary={boundary}"),
                );
            let mut body = Vec::new();
            write!(&mut body,"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{name}\"\r\nContent-Type: application/octet-stream\r\n\r\n")?;
            if let Some(start) = offset {
                file.seek(SeekFrom::Start(start))?;
                request = request.query("offset", &start.to_string());
                std::io::copy(&mut file.take(CHUNK as u64), &mut body)?;
            }
            write!(&mut body, "\r\n--{boundary}--\r\n")?;
            let response = self.execute_request(request, Some(&body))?;
            let next: u64 = response
                .header("Upload-Offset")
                .context("缺少 Upload-Offset")?
                .parse()?;
            let uploaded = data(response)?["uploaded"]
                .as_bool()
                .context("未返回上传状态")?;
            ensure!(
                next <= size && (!uploaded || next == size),
                "分片确认超出范围"
            );
            if uploaded {
                break;
            }
            ensure!(offset.is_none() || offset < Some(next), "上传偏移未推进");
            offset = Some(next);
        }
        ensure!(self.hash(key)? == hash, "上传后摘要不一致");
        Ok(())
    }
}

// Keep the first object readable at the mapped path. Every later revision is
// create-only, so two writers racing for the same revision cannot overwrite data.
pub fn split_version(name: &str) -> (&str, u32) {
    if let Some((key, version)) = name.rsplit_once(".summer-v") {
        if version.len() == 8 && version.bytes().all(|b| b.is_ascii_digit()) {
            if let Ok(n @ 1..) = version.parse() {
                return (key, n);
            }
        }
    }
    (name, 0)
}
