//! The peer controls one run per channel. Only typed events leave the native
//! protocol. In particular it cannot inject stdio, MCP configuration or argv.
mod claude;
mod deepseek;

use super::{transport::client_id, Provider, Workspace};
use anyhow::{ensure, Context, Result};
use serde_json::{json, Value};
use std::{
    collections::{HashMap, VecDeque},
    io::Write,
    path::PathBuf,
    process::{Child, Command, Stdio},
    sync::mpsc::{self, SyncSender},
    thread,
    time::{Duration, Instant},
};

trait Protocol {
    fn launch(&self, command: &mut Command, session: &Session) -> Result<Value>;
    fn receive(&mut self, session: &mut Session, frame: Value) -> Result<()>;
    fn decision(&self, request: &Value, allow: bool) -> Value;
    fn interrupt(&self, session: &Session) -> Value;
}

pub(super) struct Run {
    protocol: Box<dyn Protocol + Send>,
    session: Session,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Query {
    Models,
    RateLimits,
}

struct Session {
    cwd: PathBuf,
    query: Option<Query>,
    report_usage: bool,
    last_usage: Option<(u64, u64)>,
    model: Option<String>,
    effort: Option<String>,
    writable: bool,
    resume: Option<String>,
    id: Option<String>,
    prompt: Option<String>,
    requests: HashMap<String, Value>,
    input: SyncSender<Value>,
    output: VecDeque<Value>,
    stopping: bool,
    finished: bool,
    supports_close: bool,
    closing: Option<Instant>,
}

impl Session {
    fn send(&self, frame: Value) -> Result<()> {
        self.input
            .try_send(frame)
            .map_err(|_| anyhow::anyhow!("agent input unavailable"))
    }

    fn emit(&mut self, method: &str, params: Value) {
        self.output
            .push_back(json!({"method":format!("summer/agent/{method}"),"params":params}));
    }

    fn bind(&mut self, id: &str) -> Result<()> {
        ensure!(
            self.id.is_none()
                && !id.is_empty()
                && id.len() <= 128
                && id
                    .bytes()
                    .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'_' | b'-'))
                && self.resume.as_deref().is_none_or(|expected| expected == id),
            "invalid session"
        );
        self.id = Some(id.into());
        if self.query.is_none() {
            self.emit("session", json!({"sessionId":id}));
        }
        Ok(())
    }

    fn context_usage(&mut self, used: u64, window: u64) {
        if self.report_usage
            && self.id.is_some()
            && window > 0
            && self.last_usage != Some((used, window))
        {
            self.last_usage = Some((used, window));
            self.emit(
                "contextUsage",
                json!({"usedTokens":used,"windowTokens":window}),
            );
        }
    }

    fn text(&mut self, text: &str) -> Result<()> {
        ensure!(text.len() <= 256 * 1024, "oversized text");
        if !text.is_empty() {
            self.emit("text", json!({"text":text}));
        }
        Ok(())
    }

    fn step(&mut self, id: &str, label: &str, state: &str) {
        if !id.is_empty() && id.len() <= 256 {
            self.emit(
                "step",
                json!({"id":id,"label":label.chars().take(256).collect::<String>(),"state":state}),
            );
        }
    }

    fn approve(&mut self, protocol: &dyn Protocol, request: Value, summary: &str) -> Result<()> {
        if !self.writable
            || self.stopping
            || summary.trim().is_empty()
            || summary.len() > 16384
            || self.requests.len() >= 32
        {
            return self.send(protocol.decision(&request, false));
        }
        let id = client_id()?;
        self.requests.insert(id.clone(), request);
        self.output.push_back(
            json!({"method":"summer/agent/approval","id":id,"params":{"summary":summary}}),
        );
        Ok(())
    }

    fn finish(&mut self, status: &str) {
        self.finish_result(json!({"status":status}));
    }

    fn finish_result(&mut self, result: Value) {
        // Harness may still have an empty sidebar projection when prompt
        // completes. Give it a bounded opportunity to flush before Channel
        // tears down stdio. Cleanup never changes the actual turn result.
        if self.supports_close
            && self.query.is_none()
            && self.id.is_some()
            && self
                .send(json!({"jsonrpc":"2.0","id":10,"method":"session/close",
                "params":{"sessionId":self.id}}))
                .is_ok()
        {
            self.closing = Some(Instant::now() + Duration::from_secs(2));
        }
        self.finished = true;
        self.output.push_back(json!({"id":1,"result":result}));
    }

    fn reject_selection(&mut self) {
        self.finish_result(json!({"status":"FAILED","failureCode":"MODEL_UNAVAILABLE"}));
    }
}

fn valid_effort(s: &str) -> bool {
    s.len() <= 32
        && s.starts_with(|c: char| c.is_ascii_lowercase())
        && s.bytes()
            .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || matches!(c, b'_' | b'-'))
}

impl Run {
    pub(super) fn start(ws: &mut Workspace, frame: &Value) -> Result<(Self, Child)> {
        let params = &frame["params"];
        let query = match frame["method"].as_str() {
            Some("summer/agent/models") => Some(Query::Models),
            Some("summer/agent/rateLimits") if ws.provider == Provider::Claude => {
                Some(Query::RateLimits)
            }
            _ => None,
        };
        ensure!(frame["id"] == 1, "wrong request");
        let (cwd, prompt, writable) = if query.is_some() {
            ensure!(
                params.as_object().is_some_and(|o| o.is_empty()),
                "unexpected query parameters"
            );
            let root = ws
                .roots
                .first()
                .filter(|r| ws.permits(r))
                .context("no workspace")?;
            (root.clone(), None, false)
        } else {
            ensure!(
                frame["method"] == "summer/agent/run" && params["provider"] == json!(ws.provider),
                "wrong agent"
            );
            ensure!(
                params
                    .as_object()
                    .is_some_and(|obj| obj.keys().all(|key| matches!(
                        key.as_str(),
                        "provider"
                            | "cwd"
                            | "prompt"
                            | "sessionId"
                            | "workspaceWrite"
                            | "model"
                            | "effort"
                    ))),
                "unsupported agent settings"
            );
            let cwd = ws.path(&params["cwd"]).context("unauthorized workspace")?;
            let prompt = params["prompt"].as_str().context("missing prompt")?;
            ensure!(
                !prompt.trim().is_empty() && prompt.len() <= 256 * 1024,
                "invalid prompt"
            );
            (
                cwd,
                Some(prompt.to_owned()),
                params["workspaceWrite"]
                    .as_bool()
                    .context("missing policy")?,
            )
        };
        let field = |key: &str| {
            params
                .get(key)
                .map(|v| v.as_str().map(String::from).context("invalid selection"))
                .transpose()
        };
        let model = field("model")?;
        let effort = field("effort")?;
        ensure!(
            model.as_ref().is_none_or(|v| !v.trim().is_empty()
                && v.len() <= 256
                && !v.chars().any(char::is_control))
                && effort
                    .as_ref()
                    .is_none_or(|v| model.is_some() && valid_effort(v)),
            "invalid model selection"
        );
        let resume = match params.get("sessionId") {
            None => None,
            Some(value) => {
                let id = value.as_str().context("invalid session")?;
                if ws.provider == Provider::Deepseek && ws.threads.get(id) != Some(&cwd) {
                    let row = super::deepseek_history::query(ws, &json!({"sessionId":id}))?;
                    ensure!(
                        row["cwd"] == json!(cwd) && row["writerBusy"] == false,
                        "unavailable session"
                    );
                } else {
                    ensure!(ws.threads.get(id) == Some(&cwd), "unseen session");
                }
                Some(id.to_owned())
            }
        };
        let protocol: Box<dyn Protocol + Send> = match ws.provider {
            Provider::Claude => Box::<claude::Claude>::default(),
            Provider::Deepseek => Box::new(deepseek::DeepSeek::new(query == Some(Query::Models))?),
            _ => anyhow::bail!("wrong agent"),
        };
        let (tx, rx) = mpsc::sync_channel(32);
        let session = Session {
            cwd,
            prompt,
            query,
            // Older servers reject unknown events. Opt in outside the strict run parameters.
            report_usage: query.is_none() && frame["contextUsage"] == true,
            last_usage: None,
            model,
            effort,
            writable,
            resume,
            id: None,
            input: tx,
            output: VecDeque::new(),
            requests: HashMap::new(),
            stopping: false,
            finished: false,
            supports_close: false,
            closing: None,
        };
        let mut command = Command::new(&ws.executable);
        command
            .current_dir(&session.cwd)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::null());
        let init = protocol.launch(&mut command, &session)?;
        session.send(init)?;
        let mut child = command.spawn()?;
        let mut stdin = child.stdin.take().context("agent stdin")?;
        thread::spawn(move || {
            for value in rx {
                if writeln!(stdin, "{value}")
                    .and_then(|_| stdin.flush())
                    .is_err()
                {
                    break;
                }
            }
        });
        Ok((Self { protocol, session }, child))
    }

    pub(super) fn active(&self) -> bool {
        !self.session.finished || self.session.closing.is_some()
    }

    pub(super) fn executing(&self) -> bool {
        self.active() && self.session.query.is_none()
    }

    pub(super) fn control(&mut self, frame: &Value) -> Result<()> {
        let s = &mut self.session;
        if s.finished || s.stopping || s.query.is_some() {
            return Ok(());
        }
        if frame["method"] == "summer/agent/interrupt" {
            s.stopping = true;
            if s.prompt.is_some() {
                s.finish("INTERRUPTED");
            } else {
                s.send(self.protocol.interrupt(s))?;
            }
        } else {
            ensure!(frame.get("method").is_none(), "unsupported operation");
            let id = frame["id"].as_str().context("approval id")?;
            let request = s.requests.remove(id).context("unknown approval")?;
            s.send(
                self.protocol
                    .decision(&request, frame["result"]["allow"] == true),
            )?;
            s.emit("resolved", json!({"id":id}));
        }
        Ok(())
    }

    pub(super) fn receive(&mut self, frame: Option<Value>) -> Result<()> {
        if self.session.closing.is_some() {
            if frame.is_none_or(|v| v["id"] == 10 && v.get("method").is_none()) {
                self.session.closing = None;
            }
        } else if self.active() {
            self.protocol
                .receive(&mut self.session, frame.context("agent exited")?)?;
        }
        Ok(())
    }

    pub(super) fn next(&mut self, ws: &mut Workspace) -> Option<Value> {
        if self
            .session
            .closing
            .is_some_and(|deadline| Instant::now() < deadline)
            && self.session.output.front().is_some_and(|v| v["id"] == 1)
        {
            return None;
        }
        let frame = self.session.output.pop_front()?;
        if self.session.finished && frame["id"] == 1 {
            self.session.closing = None;
        }
        if self.session.query.is_some() && frame["id"] != 1 {
            return None;
        }
        if frame["method"] == "summer/agent/session" {
            ws.threads
                .insert(self.session.id.clone()?, self.session.cwd.clone());
        }
        Some(frame)
    }
}
