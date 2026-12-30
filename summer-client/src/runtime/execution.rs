//! One owner processes all commands and Codex events in order. Reader threads
//! only decode bounded JSON lines; they cannot change policy or send commands.
use super::{
    agent, desktop,
    images::Images,
    policy::Scope,
    transfer::{self, Transfer},
    Provider, Workspace,
};
use anyhow::{ensure, Context, Result};
use serde_json::{json, Value};
use std::{
    collections::{HashMap, HashSet},
    io::{BufRead, BufReader, Read, Write},
    path::PathBuf,
    process::Child,
    sync::mpsc::{self, Receiver, SyncSender},
    thread,
};
use summer_client::{codex, local};

const FRAME: usize = 2 * 1024 * 1024;
const LOCAL_LIMIT: usize = 16 * 1024 * 1024;
type Event = (String, Option<Value>);

pub struct Worker {
    pub ws: Workspace,
    channels: HashMap<String, Channel>,
    sender: SyncSender<Event>,
    receiver: Receiver<Event>,
}
#[derive(Default)]
struct Channel {
    process: Option<Child>,
    agent: Option<agent::Run>,
    pending: HashMap<String, (String, Value)>,
    requests: HashSet<String>,
    projects: HashMap<String, Vec<PathBuf>>,
    catalog: Option<(String, Vec<PathBuf>)>,
    scope: Scope,
    transfer: Transfer,
    attachment: Option<Receiver<(Value, Transfer)>>,
    upload: String,
    submitted: Option<String>,
    sampling: Option<String>,
}
fn rejected(id: &Value) -> Value {
    json!({"id":id,"error":{"code":-32000,"message":"Operation outside the approved Codex runtime"}})
}
fn packet(channel: &str, frame: Option<Value>) -> Value {
    if let Some(v) = frame {
        json!({"channel":channel,"kind":"frame","frame":v})
    } else {
        json!({"channel":channel,"kind":"closed"})
    }
}

impl Worker {
    pub fn executing(&self) -> bool {
        self.channels.values().any(|c| {
            c.agent.as_ref().is_some_and(agent::Run::executing)
                || c.submitted.is_some()
                || c.sampling.is_some()
                || c.pending.values().any(|(op, _)| op == "turn/start")
        })
    }
    pub fn idle(&self) -> bool {
        self.channels.is_empty()
    }
    pub fn new(ws: Workspace) -> Self {
        let (sender, receiver) = mpsc::sync_channel(64);
        Self {
            ws,
            channels: HashMap::new(),
            sender,
            receiver,
        }
    }
    pub fn dispatch(&mut self, p: &Value) -> Result<Option<Value>> {
        let key = p["channel"].as_str().context("missing channel")?;
        match p["kind"].as_str() {
            Some("open") => {
                if self.channels.len() >= 12 && !self.channels.contains_key(key) {
                    return Ok(Some(packet(key, None)));
                }
                self.channels.entry(key.into()).or_default();
            }
            Some("close") => {
                if let Some(id) = self
                    .channels
                    .remove(key)
                    .and_then(|mut c| c.sampling.take())
                {
                    self.ws.sampling.remove(&id);
                }
            }
            Some("frame") => {
                if let Some(c) = self.channels.get_mut(key) {
                    let frame = &p["frame"];
                    ensure!(frame.is_object(), "missing RPC");
                    let response = c.send(&mut self.ws, key, frame.clone(), &self.sender);
                    match response {
                        Ok(Some(reply)) => return Ok(Some(packet(key, Some(reply)))),
                        Err(_) if c.agent.is_some() => return Ok(Some(packet(key, None))),
                        Err(_) if self.ws.provider != Provider::Codex => {
                            return Ok(Some(packet(
                                key,
                                Some(
                                    json!({"id":frame["id"],"error":{"code":-32000,"message":"Agent request rejected"}}),
                                ),
                            )))
                        }
                        Err(e) if e.is::<std::io::Error>() && c.process.is_some() => {
                            return Ok(Some(packet(key, None)))
                        }
                        Err(_) if !frame["id"].is_null() => {
                            return Ok(Some(packet(key, Some(rejected(&frame["id"])))))
                        }
                        _ => {}
                    }
                }
            }
            _ => anyhow::bail!("bad channel operation"),
        }
        Ok(None)
    }
    pub fn next(&mut self) -> Option<Value> {
        for (key, channel) in &mut self.channels {
            if let Some(frame) = channel
                .agent
                .as_mut()
                .and_then(|run| run.next(&mut self.ws))
            {
                return Some(packet(key, Some(frame)));
            }
            if let Some(Ok((frame, transfer))) = channel.attachment.as_ref().map(Receiver::try_recv)
            {
                channel.attachment = None;
                channel.transfer = transfer;
                return Some(packet(key, Some(frame)));
            }
        }
        while let Ok((key, frame)) = self.receiver.try_recv() {
            let Some(c) = self.channels.get_mut(&key) else {
                continue;
            };
            if let Some(run) = c.agent.as_mut() {
                if !run.active() {
                    continue;
                }
                if run.receive(frame).is_err() {
                    return Some(packet(&key, None));
                }
                if let Some(frame) = run.next(&mut self.ws) {
                    return Some(packet(&key, Some(frame)));
                }
                continue;
            }
            // A native file confirmation must not stall other channels or heartbeats.
            if let Some(reply) = &frame {
                if c.start_attachment(&self.ws, reply) {
                    continue;
                }
            }
            let result = frame
                .and_then(|frame| c.filter(&mut self.ws, frame).ok())
                .filter(|v| v.to_string().len() <= FRAME);
            return Some(packet(&key, result));
        }
        None
    }
}

impl Drop for Channel {
    fn drop(&mut self) {
        if let Some(child) = &mut self.process {
            child.stdin.take();
            let _ = child.kill();
            let _ = child.wait();
        }
    }
}
impl Channel {
    fn start_attachment(&mut self, ws: &Workspace, reply: &Value) -> bool {
        if reply.get("method").is_some() || reply.get("result").is_none() {
            return false;
        }
        let id = reply["id"].clone();
        let Some((method, p)) = self.pending.get(&id.to_string()) else {
            return false;
        };
        if method != "summer/file/read"
            || !p["fileId"]
                .as_str()
                .is_some_and(|s| s.starts_with("input-"))
        {
            return false;
        }
        let Some(root) = self.read_root(ws, p).cloned() else {
            return false;
        };
        let p = p.clone();
        self.pending.remove(&id.to_string());
        self.transfer = Transfer::default();
        let home = ws.home.clone();
        let page = reply["result"].clone();
        let (tx, rx) = mpsc::channel();
        self.attachment = Some(rx);
        thread::spawn(move || {
            let mut transfer = Transfer::default();
            let result = transfer
                .published(&p, &page, &root, &home)
                .unwrap_or(json!({}));
            let _ = tx.send((json!({"id":id,"result":result}), transfer));
        });
        true
    }

    fn read_root<'a>(&self, ws: &'a Workspace, p: &Value) -> Option<&'a PathBuf> {
        let key = p["threadId"].as_str()?;
        ws.threads.get(key).filter(|root| {
            ws.permits(root) && self.scope.read.as_ref().is_some_and(|(t, _)| t == key)
        })
    }

    fn start(&mut self, mut child: Child, key: String, tx: SyncSender<Event>) -> Result<()> {
        let mut output = BufReader::new(child.stdout.take().context("missing stdout")?);
        self.process = Some(child);
        thread::spawn(move || {
            let mut bytes = Vec::new();
            loop {
                bytes.clear();
                if output
                    .by_ref()
                    .take((LOCAL_LIMIT + 1) as u64)
                    .read_until(b'\n', &mut bytes)
                    .is_err()
                    || bytes.len() > LOCAL_LIMIT
                    || !bytes.ends_with(b"\n")
                {
                    break;
                }
                let Ok(v) = serde_json::from_slice::<Value>(&bytes) else {
                    break;
                };
                if !v.is_object() {
                    break;
                }
                if tx.send((key.clone(), Some(v))).is_err() {
                    return;
                }
            }
            let _ = tx.send((key, None));
        });
        Ok(())
    }

    fn special(&mut self, ws: &mut Workspace, m: &str, p: &Value) -> Result<Value> {
        match m {
            "summer/agent/history" if ws.provider == Provider::Deepseek => {
                super::deepseek_history::query(ws, p)
            }
            "summer/agent/projects" if ws.provider != Provider::Codex => {
                ensure!(
                    p.as_object().is_some_and(|v| v.is_empty()),
                    "unexpected catalog parameters"
                );
                Ok(json!({"directories":super::projects::directories(ws)?}))
            }
            "summer/projectFiles/chunk" if ws.project_files => {
                let chunk = p["data"].as_str().context("chunk")?;
                ensure!(
                    p["offset"].as_u64() == Some(self.upload.len() as u64)
                        && chunk.len() == 4 * 1024 * 1024
                        && self.upload.len() < 8 * 1024 * 1024,
                    "invalid project file chunk"
                );
                self.upload.push_str(chunk);
                Ok(json!({"offset":self.upload.len()}))
            }
            "summer/projectFiles" if ws.project_files => {
                let upload = std::mem::take(&mut self.upload);
                Ok(summer_client::files::workspace_request(
                    &ws.roots, p, upload,
                ))
            }
            "summer/projectFolders" => {
                let root = ws.path(&p["root"]).context("root")?;
                let path = ws.path(&p["path"]).context("path")?;
                ensure!(
                    !path
                        .strip_prefix(root)?
                        .iter()
                        .any(|s| s.as_encoded_bytes().starts_with(b".")),
                    "hidden folder"
                );
                let folders = if p["listChildren"] == true {
                    local::folders(&path)?
                } else {
                    local::Root::open(&path)?;
                    vec![]
                };
                Ok(json!({"valid":true,"folders":folders}))
            }
            "summer/projectPin" => {
                let project = p["projectId"].as_str().context("project")?;
                ensure!(
                    p.as_object().is_some_and(|o| o.len() == 2)
                        && self
                            .projects
                            .get(project)
                            .is_some_and(|paths| paths.iter().any(|root| ws.permits(root))),
                    "unseen project"
                );
                desktop::pin(&ws.home, project, p["pinned"].as_bool().context("pinned")?)
            }
            "summer/activeThreads" => desktop::active(&ws.home, &ws.threads),
            "summer/image/upload" => {
                let id = p["threadId"].as_str().context("thread")?;
                ensure!(self.scope.opened.as_deref() == Some(id), "unknown thread");
                if self.scope.images.is_none() {
                    self.scope.images = Some(Images::new(&ws.home, id)?);
                }
                self.scope.images.as_mut().context("images")?.append(p)
            }
            "summer/image/next" => {
                ensure!(p.as_object().is_some_and(|o| o.len() == 1), "invalid frame");
                Ok(
                    json!({"chunk":self.transfer.next_image(p["offset"].as_u64().context("offset")? as usize)?}),
                )
            }
            "summer/file/next" => {
                ensure!(p.as_object().is_some_and(|o| o.len() == 1), "invalid frame");
                let (id, _) = self.scope.read.as_ref().context("no thread")?;
                let root = ws
                    .threads
                    .get(id)
                    .filter(|r| ws.permits(r))
                    .context("scope")?;
                self.transfer
                    .next_file(p["offset"].as_u64().context("offset")?, root)
            }
            _ => anyhow::bail!("unsupported method"),
        }
    }

    fn send(
        &mut self,
        ws: &mut Workspace,
        key: &str,
        mut frame: Value,
        tx: &SyncSender<Event>,
    ) -> Result<Option<Value>> {
        ensure!(self.sampling.is_none(), "private channel");
        ensure!(self.attachment.is_none(), "pending attachment");
        let id = frame["id"].clone();
        let method = frame["method"].as_str().unwrap_or("").to_owned();
        let m = method.as_str();
        let p = frame.get("params").cloned().unwrap_or(json!({}));
        if ws.provider != Provider::Codex {
            if let Some(run) = &mut self.agent {
                run.control(&frame)?;
                return Ok(None);
            }
            if !matches!(
                m,
                "summer/projectFiles"
                    | "summer/projectFiles/chunk"
                    | "summer/projectFolders"
                    | "summer/agent/projects"
                    | "summer/agent/history"
            ) {
                let (run, child) = agent::Run::start(ws, &frame)?;
                self.agent = Some(run);
                self.start(child, key.to_owned(), tx.clone())?;
                return Ok(None);
            }
        }
        if m == "summer/suggest" {
            let thread = p["threadId"].as_str().context("thread")?.to_string();
            let turn = p["expectedTurnId"].as_str().context("turn")?.to_string();
            let root = ws
                .threads
                .get(&thread)
                .filter(|r| ws.permits(r))
                .context("scope")?
                .clone();
            ensure!(self.process.is_none(), "busy");
            if desktop::busy(&ws.home, &thread) || !ws.sampling.insert(thread.clone()) {
                return Ok(Some(json!({"id":id,"result":{}})));
            }
            self.sampling = Some(thread.clone());
            let (env, tx, key) = (ws.clone(), tx.clone(), key.to_owned());
            thread::spawn(move || {
                let result = desktop::suggest(&env, &thread, &turn, &root).unwrap_or(json!({}));
                let _ = tx.send((key, Some(json!({"id":id,"result":result}))));
            });
            return Ok(None);
        }
        if m.starts_with("summer/") && !matches!(m, "summer/image/screenshot" | "summer/file/read")
        {
            ensure!(!id.is_null(), "missing id");
            let answer = match self.special(ws, m, &p) {
                Ok(result) => json!({"id":id,"result":result}),
                Err(_) if m == "summer/projectFolders" => json!({"id":id,"result":{"valid":false}}),
                Err(_) => rejected(&id),
            };
            return Ok(Some(answer));
        }
        if frame.get("method").is_none() {
            ensure!(
                self.requests.remove(&id.to_string()),
                "unrequested response"
            );
        } else {
            ensure!(self.scope.allowed(ws, m, &p), "outside workspace");
            let mut pending = m;
            match m {
                "thread/name/set" => self.scope.branch = None,
                "project/list" if p["summerCatalog"] == true => {
                    frame["params"]
                        .as_object_mut()
                        .unwrap()
                        .remove("summerCatalog");
                    pending = "summer/catalog"
                }
                "summer/image/screenshot" | "summer/file/read" => {
                    let mut query = json!({"threadId":p["threadId"],"itemsView":"summary","limit":10,"sortDirection":"desc"});
                    if let Some(cursor) = p.get("cursor") {
                        query["cursor"] = cursor.clone()
                    }
                    frame = json!({"method":"thread/turns/list","params":query,"id":id});
                }
                "turn/start" => {
                    if let Some(images) = &self.scope.images {
                        frame["params"]
                            .as_object_mut()
                            .unwrap()
                            .remove("summerImageCount");
                        for path in &images.paths {
                            frame["params"]["input"]
                                .as_array_mut()
                                .context("input")?
                                .push(json!({"type":"localImage","path":path}))
                        }
                    }
                }
                _ => {}
            }
            if !id.is_null() {
                ensure!(
                    !self.pending.contains_key(&id.to_string()) && self.pending.len() < 256,
                    "invalid pending request"
                );
                self.pending.insert(id.to_string(), (pending.to_owned(), p));
            }
        }
        let bytes = serde_json::to_vec(&frame)?;
        ensure!(bytes.len() <= FRAME, "oversized RPC");
        if self.process.is_none() {
            self.start(
                codex::spawn(&ws.executable, &ws.home, ws.cwd())?,
                key.to_owned(),
                tx.clone(),
            )?;
        }
        let child = self
            .process
            .as_mut()
            .and_then(|c| c.stdin.as_mut())
            .context("closed")?;
        child.write_all(&bytes)?;
        if m == "turn/start" {
            if let Some(img) = self.scope.images.as_mut() {
                img.submitted = true;
            }
        }
        child.write_all(b"\n")?;
        child.flush()?;
        Ok(None)
    }

    fn filter(&mut self, ws: &mut Workspace, mut frame: Value) -> Result<Value> {
        let id = frame["id"].clone();
        if self.sampling.is_some() {
            return Ok(frame);
        }
        if let Some(method) = frame["method"].as_str() {
            if method == "account/rateLimits/updated" {
                return Ok(
                    json!({"method":method,"params":super::rate_limits::codex(&frame["params"])}),
                );
            }
            if !id.is_null() {
                self.requests.insert(id.to_string());
            }
            if method == "turn/completed" {
                let p = &frame["params"];
                if self.submitted.is_some()
                    && self.submitted.as_deref() == p["turn"]["id"].as_str()
                    && self.scope.opened.as_deref() == p["threadId"].as_str()
                {
                    self.submitted = None;
                    if p["turn"]["status"] == "completed" {
                        ws.schedule(&p["threadId"])
                    }
                }
            }
        } else if let Some((method, p)) = self.pending.remove(&id.to_string()) {
            if method == "account/rateLimits/read" {
                return Ok(if frame["result"].is_object() {
                    json!({"id":id,"result":super::rate_limits::codex(&frame["result"])})
                } else {
                    json!({"id":id,"error":{"code":-32000,"message":"Rate limits unavailable"}})
                });
            }
            if frame.get("error").is_some() {
                if method == "turn/start" {
                    if let Some(img) = self.scope.images.as_mut() {
                        img.submitted = false;
                    }
                }
                return Ok(frame);
            }
            let v = &mut frame["result"];
            match method.as_str() {
                "config/read" => {
                    *v = json!({"config":{"model":v["config"]["model"],"model_reasoning_effort":v["config"]["model_reasoning_effort"]}})
                }
                "project/list" | "summer/catalog" => {
                    let catalog = method == "summer/catalog";
                    let pins = if catalog {
                        HashMap::new()
                    } else {
                        desktop::pins(&ws.home).unwrap_or_default()
                    };
                    let mut rows = vec![];
                    let mut discovered = if p["cursor"].is_null() {
                        Some(Vec::new())
                    } else {
                        self.catalog
                            .take()
                            .filter(|(cursor, _)| p["cursor"] == *cursor)
                            .map(|(_, roots)| roots)
                    };
                    for row in v["data"].as_array().context("projects")? {
                        let id = row["id"].as_str().context("project")?;
                        let roots: Vec<PathBuf> = row["roots"]
                            .as_array()
                            .context("roots")?
                            .iter()
                            .filter_map(|r| ws.project_root(&r["path"]))
                            .collect();
                        if let Some(paths) = discovered.as_mut().filter(|_| ws.protected.is_some())
                        {
                            for root in &roots {
                                if !paths.contains(root) {
                                    paths.push(root.clone());
                                }
                            }
                        }
                        if roots.is_empty() && !catalog {
                            continue;
                        }
                        let mut item = json!({"id":id,"name":row["name"],"roots":roots.iter().map(|path|json!({"path":path})).collect::<Vec<_>>()});
                        if !catalog {
                            self.projects.insert(id.to_string(), roots);
                        }
                        if let Some(pos) = pins.get(id) {
                            item["summerPinPosition"] = json!(pos)
                        }
                        rows.push(item)
                    }
                    // Replace the scope only after a complete local App Server response.
                    if let Some(paths) = discovered.filter(|_| ws.protected.is_some()) {
                        if let Some(cursor) = v["nextCursor"].as_str().filter(|s| !s.is_empty()) {
                            self.catalog = Some((cursor.to_owned(), paths));
                        } else {
                            ws.roots = paths;
                        }
                    }
                    v["data"] = json!(rows)
                }
                "thread/list" => {
                    let mut allowed = HashSet::new();
                    v["data"]
                        .as_array_mut()
                        .context("threads")?
                        .retain_mut(|row| {
                            let Some(key) = ws.admit(row) else {
                                return false;
                            };
                            row["summerWriterBusy"] =
                                json!(!ws.sampling.contains(&key) && desktop::busy(&ws.home, &key));
                            allowed.insert(key);
                            true
                        });
                    if let Some(states) = v.get_mut("readStates").and_then(Value::as_object_mut) {
                        states.retain(|k, _| allowed.contains(k));
                    }
                }
                "thread/start" | "thread/resume" | "thread/read" | "thread/fork" => {
                    let Some(key) = ws.admit(&v["thread"]) else {
                        return Ok(rejected(&id));
                    };
                    if method == "thread/read" {
                        if let Some(usage) = desktop::context_usage(&ws.home, &v["thread"]) {
                            v["thread"]["summerContextUsage"] = usage;
                        }
                        self.transfer = Transfer::default();
                        self.scope.read = Some((key, v["readState"]["revision"].clone()))
                    } else if method == "thread/fork" {
                        self.scope.branch = Some(key)
                    } else {
                        self.scope.opened = Some(key)
                    }
                }
                "turn/start" => self.submitted = v["turn"]["id"].as_str().map(str::to_owned),
                "thread/items/read" => {
                    *v = self.transfer.generated(&p, v).unwrap_or(json!({"data":[]}));
                    return Ok(frame);
                }
                "summer/file/read" | "summer/image/screenshot" => {
                    *v = self
                        .read_root(ws, &p)
                        .and_then(|root| self.transfer.published(&p, v, root, &ws.home).ok())
                        .unwrap_or(json!({}));
                    return Ok(frame);
                }
                _ => {}
            }
        }
        transfer::redact(&mut frame);
        Ok(frame)
    }
}

#[cfg(test)]
mod project_file_tests {
    use super::*;
    use base64::{engine::general_purpose::STANDARD, Engine};

    #[test]
    fn bridge_switch_bounds_uploads_and_reads_to_execution_roots() -> Result<()> {
        let tmp = tempfile::tempdir()?;
        let base = tmp.path().canonicalize()?;
        let root = base.join("project");
        std::fs::create_dir(&root)?;
        std::fs::write(base.join("outside"), "secret")?;
        std::os::unix::fs::symlink(base.join("outside"), root.join("link"))?;
        std::fs::write(root.join(".hidden"), "secret")?;
        std::fs::write(root.join("secrets.json"), "secret")?;
        let mut ws = Workspace {
            provider: super::super::Provider::Codex,
            executable: base.join("unused"),
            home: base.join("home"),
            roots: vec![root.clone()],
            protected: None,
            full: true,
            project_files: false,
            deepseek: Default::default(),
            threads: HashMap::new(),
            sampling: HashSet::new(),
            upload: None,
        };
        let mut channel = Channel::default();
        let method = "summer/projectFiles";
        let list = json!({"directory":root,"path":[],"operation":"list","args":{}});
        assert!(channel.special(&mut ws, method, &list).is_err());
        ws.project_files = true;
        assert_eq!(
            channel.special(&mut ws, method, &list)?,
            json!({"value":[]})
        );
        for path in [
            json!(["link"]),
            json!([".hidden"]),
            json!(["secrets.json"]),
            json!(["..", "outside"]),
        ] {
            let request = json!({"directory":root,"path":path,"operation":"preview","args":{}});
            assert!(channel.special(&mut ws, method, &request)?["error"].is_string());
        }
        let outside = json!({"directory":base,"path":[],"operation":"list","args":{}});
        assert_eq!(
            channel.special(&mut ws, method, &outside)?["error"],
            "ACCESS_DENIED"
        );
        let data = vec![b'a'; 8 * 1024 * 1024];
        let encoded = STANDARD.encode(&data);
        let size = 4 * 1024 * 1024;
        for offset in [0, size] {
            let part = json!({"offset":offset,"data":&encoded[offset..offset+size]});
            let ack = channel.special(&mut ws, "summer/projectFiles/chunk", &part)?;
            assert_eq!(ack["offset"], offset + size);
        }
        let upload = json!({"directory":root,"path":["demo.txt"],"operation":"add",
            "args":{"offset":2*size,"content":&encoded[2*size..]}});
        assert_eq!(
            channel.special(&mut ws, method, &upload)?["value"]["size"],
            data.len()
        );
        assert_eq!(std::fs::read(root.join("demo.txt"))?, data);
        let duplicate = json!({"directory":root,"path":["demo.txt"],"operation":"add",
            "args":{"offset":0,"content":""}});
        assert_eq!(
            channel.special(&mut ws, method, &duplicate)?["error"],
            "CONFLICT"
        );
        let read = json!({"directory":root,"path":["demo.txt"],"operation":"read",
            "args":{"offset":1,"maxBytes":3}});
        assert_eq!(
            channel.special(&mut ws, method, &read)?["value"]["content"],
            "YWFh"
        );
        assert!(channel.process.is_none());
        Ok(())
    }
}
