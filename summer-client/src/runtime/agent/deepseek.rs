use super::*;

#[derive(Default)]
pub(super) struct DeepSeek {
    tools: HashMap<String, String>,
    initialized: bool,
    scratch: Option<tempfile::TempDir>,
    pending: Option<(u64, &'static str, String)>,
    serial: u64,
    options: Vec<Value>,
    remaining: VecDeque<(String, String)>,
    default_model: Option<String>,
}

fn config<'a>(result: &'a Value, key: &str) -> Option<&'a Value> {
    result["configOptions"]
        .as_array()?
        .iter()
        .find(|o| o["id"] == key && o["type"] == "select")
}

fn current<'a>(result: &'a Value, key: &str) -> Option<&'a str> {
    config(result, key)?["currentValue"].as_str()
}

// ACP supports flat options and groups. Keep the native value intact, including
// provider identity, and never forward unrelated fields from the native profile.
fn choices<'a>(result: &'a Value, key: &str) -> Vec<(&'a str, &'a str)> {
    let Some(items) = config(result, key).and_then(|o| o["options"].as_array()) else {
        return vec![];
    };
    items
        .iter()
        .flat_map(|entry| {
            entry["options"]
                .as_array()
                .map(Vec::as_slice)
                .unwrap_or_else(|| std::slice::from_ref(entry))
        })
        .filter_map(|item| {
            let id = item["value"].as_str().filter(|v| {
                !v.trim().is_empty() && v.len() <= 256 && !v.chars().any(char::is_control)
            })?;
            let name = item["name"]
                .as_str()
                .filter(|v| !v.is_empty() && v.len() <= 256)
                .unwrap_or(id);
            Some((id, name))
        })
        .take(128)
        .collect()
}

impl DeepSeek {
    pub(super) fn new(catalog: bool) -> Result<Self> {
        Ok(Self {
            scratch: catalog.then(tempfile::tempdir).transpose()?,
            serial: 3,
            ..Self::default()
        })
    }

    fn set(&mut self, s: &Session, key: &'static str, value: &str) -> Result<()> {
        self.serial += 1;
        self.pending = Some((self.serial, key, value.to_owned()));
        s.send(
            json!({"jsonrpc":"2.0","id":self.serial,"method":"session/set_config_option",
            "params":{"sessionId":s.id,"configId":key,"value":value}}),
        )
    }

    fn next_model(&mut self, s: &mut Session) -> Result<()> {
        if let Some((id, _)) = self.remaining.front().cloned() {
            self.set(s, "model", &id)
        } else {
            s.finish_result(json!({"options":self.options,"defaultModel":self.default_model}));
            Ok(())
        }
    }

    fn describe(&mut self, s: &mut Session, result: &Value) -> Result<()> {
        let id = current(result, "model").context("missing ACP model")?;
        if self.default_model.is_none() {
            self.default_model = Some(id.into());
            let mut models = choices(result, "model");
            models.sort_by_key(|(value, _)| *value != id);
            self.remaining = models
                .into_iter()
                .map(|(v, n)| (v.to_owned(), n.to_owned()))
                .collect();
        }
        let (model, name) = self.remaining.pop_front().context("missing ACP choices")?;
        ensure!(id == model, "unexpected ACP model");
        let efforts: Vec<_> = choices(result, "reasoning_effort")
            .into_iter()
            .map(|(value, _)| value)
            .filter(|v| valid_effort(v))
            .take(16)
            .collect();
        let default = current(result, "reasoning_effort").filter(|e| efforts.contains(e));
        self.options.push(
            json!({"model":model,"displayName":name,"efforts":efforts,"defaultEffort":default}),
        );
        self.next_model(s)
    }

    fn configure(&mut self, s: &mut Session, result: &Value) -> Result<()> {
        if s.query == Some(Query::Models) {
            return self.describe(s, result);
        }
        for (key, value) in [
            ("model", s.model.clone()),
            ("reasoning_effort", s.effort.clone()),
        ] {
            let Some(value) = value else { continue };
            if !choices(result, key).iter().any(|(id, _)| *id == value) {
                s.reject_selection();
                return Ok(());
            }
            if current(result, key) != Some(value.as_str()) {
                ensure!(self.serial < 5, "too many ACP config updates");
                return self.set(s, key, &value);
            }
        }
        let prompt = s.prompt.take().context("repeated prompt")?;
        s.send(json!({"jsonrpc":"2.0","id":3,"method":"session/prompt",
            "params":{"sessionId":s.id,"prompt":[{"type":"text","text":prompt}]}}))
    }
}

impl Protocol for DeepSeek {
    fn launch(&self, command: &mut Command, s: &Session) -> Result<Value> {
        command.args(["--profile", "acp"]).env(
            "DSH_PERMISSION_MODE",
            if s.writable {
                "workspace-write"
            } else {
                "read-only"
            },
        );
        if let Some(dir) = &self.scratch {
            // Query model-dependent levels in a disposable, unprompted session.
            let patch = dir.path().join("catalog.yml");
            std::fs::write(&patch,json!([{"id":"session-persistence-jsonl","config":{"root":dir.path().join("sessions")}}]).to_string())?;
            command.arg("--patch").arg(patch);
        }
        Ok(
            json!({"jsonrpc":"2.0","id":1,"method":"initialize","params":{
            "protocolVersion":1,"clientCapabilities":{},"clientInfo":{"name":"summer-client","version":env!("CARGO_PKG_VERSION")}}}),
        )
    }

    fn receive(&mut self, s: &mut Session, frame: Value) -> Result<()> {
        ensure!(frame["jsonrpc"] == "2.0", "expected ACP");
        let params = &frame["params"];
        if let Some(method) = frame["method"].as_str() {
            match method {
                "session/update"
                    if s.query.is_none()
                        && s.prompt.is_none()
                        && s.id.is_some()
                        && params["sessionId"] == json!(s.id) =>
                {
                    let update = &params["update"];
                    match update["sessionUpdate"].as_str() {
                        Some("usage_update") => {
                            if let (Some(used), Some(size)) =
                                (update["used"].as_u64(), update["size"].as_u64())
                            {
                                s.context_usage(used, size);
                            }
                        }
                        Some("agent_message_chunk") if update["content"]["type"] == "text" => {
                            s.text(update["content"]["text"].as_str().context("text")?)?
                        }
                        Some("tool_call" | "tool_call_update") => {
                            let id = update["toolCallId"].as_str().context("tool id")?;
                            ensure!(id.len() <= 256 && self.tools.len() < 256, "invalid tool");
                            if let Some(title) =
                                update["title"].as_str().filter(|v| v.len() <= 16384)
                            {
                                self.tools.insert(id.into(), title.into());
                            }
                            let state = match update["status"].as_str() {
                                Some("completed") => "SUCCEEDED",
                                Some("failed") => "FAILED",
                                _ => "RUNNING",
                            };
                            s.step(id, self.tools.get(id).map_or("工具", String::as_str), state);
                            if state != "RUNNING" {
                                self.tools.remove(id);
                            }
                        }
                        _ => {}
                    }
                }
                "session/request_permission" => {
                    let call = &params["toolCall"];
                    let summary = if s.id.is_some() && params["sessionId"] == json!(s.id) {
                        call["title"].as_str().or_else(|| {
                            self.tools
                                .get(call["toolCallId"].as_str()?)
                                .map(String::as_str)
                        })
                    } else {
                        None
                    }
                    .unwrap_or_default()
                    .to_owned();
                    s.approve(self, frame, &summary)?;
                }
                _ if !frame["id"].is_null() => s.send(json!({"jsonrpc":"2.0","id":frame["id"],
                    "error":{"code":-32601,"message":"Unsupported client request"}}))?,
                _ => {}
            }
            return Ok(());
        }
        let result = &frame["result"];
        if let Some((expected, key, value)) = self.pending.take() {
            ensure!(
                frame["id"] == expected,
                "unexpected ACP configuration response"
            );
            if frame.get("error").is_some() || current(result, key) != Some(value.as_str()) {
                if s.query == Some(Query::Models) {
                    self.remaining.pop_front();
                    return self.next_model(s);
                }
                s.reject_selection();
                return Ok(());
            }
            return self.configure(s, result);
        }
        if let Some(error) = frame.get("error") {
            // ACP also uses -32603 for a *completed*, failed turn. A generic
            // RPC error after enqueue is ambiguous. Never forward native text.
            let expected = if !self.initialized {
                1
            } else if s.id.is_none() {
                2
            } else {
                3
            };
            ensure!(
                frame["id"] == expected && error.is_object(),
                "unexpected ACP error"
            );
            let message = error["message"].as_str().unwrap_or_default();
            let failed = message
                .strip_prefix("Internal error: turn failed: ")
                .or_else(|| message.strip_prefix("turn failed: "));
            if error["data"]["code"] == "MISSING_CREDENTIAL"
                || failed.is_some_and(|reason| reason.contains("no API key for provider route"))
            {
                s.finish_result(json!({"status":"FAILED","failureCode":"AUTHENTICATION_FAILED"}));
            } else if s.prompt.is_some() || failed.is_some() {
                s.finish("FAILED");
            } else {
                s.finish("UNKNOWN");
            }
            return Ok(());
        }
        match frame["id"].as_u64() {
            Some(1) if !self.initialized => {
                ensure!(
                    result["protocolVersion"] == 1
                        && result["agentInfo"]["name"] == "deepseek-harness-acp",
                    "wrong ACP agent"
                );
                self.initialized = true;
                s.supports_close =
                    result["agentCapabilities"]["sessionCapabilities"]["close"].is_object();
                let mut params = json!({"cwd":s.cwd,"mcpServers":[]});
                let method = if let Some(id) = &s.resume {
                    ensure!(
                        result["agentCapabilities"]["sessionCapabilities"]["resume"].is_object(),
                        "resume unavailable"
                    );
                    params["sessionId"] = json!(id);
                    "session/resume"
                } else {
                    "session/new"
                };
                s.send(json!({"jsonrpc":"2.0","id":2,"method":method,"params":params}))?;
            }
            Some(2) if self.initialized && s.id.is_none() && result.is_object() => {
                let id = s
                    .resume
                    .clone()
                    .or_else(|| result["sessionId"].as_str().map(str::to_owned))
                    .context("session")?;
                s.bind(&id)?;
                return self.configure(s, result);
            }
            Some(3) if s.query.is_none() && s.id.is_some() && s.prompt.is_none() => {
                s.finish(match result["stopReason"].as_str() {
                    Some("end_turn") => "SUCCEEDED",
                    Some("cancelled") => "INTERRUPTED",
                    Some("max_tokens" | "max_turn_requests" | "refusal") => "FAILED",
                    _ => "UNKNOWN",
                })
            }
            _ => anyhow::bail!("unexpected ACP response"),
        }
        Ok(())
    }

    fn decision(&self, frame: &Value, allow: bool) -> Value {
        let kind = if allow { "allow_once" } else { "reject_once" };
        let option = frame["params"]["options"]
            .as_array()
            .and_then(|options| options.iter().find(|o| o["kind"] == kind))
            .and_then(|o| o["optionId"].as_str());
        let outcome = match option {
            Some(id) => json!({"outcome":"selected","optionId":id}),
            None => json!({"outcome":"cancelled"}),
        };
        json!({"jsonrpc":"2.0","id":frame["id"],"result":{"outcome":outcome}})
    }

    fn interrupt(&self, s: &Session) -> Value {
        json!({"jsonrpc":"2.0","method":"session/cancel","params":{"sessionId":s.id}})
    }
}
