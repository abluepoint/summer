use super::*;

#[derive(Default)]
pub(super) struct Claude {
    tools: HashMap<String, String>,
    sent_text: bool,
    streamed: String,
    window: Option<u64>,
    last_message: Option<(String, u64)>,
}

impl Claude {
    // Only the latest parent message represents the current context. Result
    // usage and modelUsage input/output counters accumulate across tool calls.
    fn message_usage(&mut self, s: &mut Session, message: &Value) {
        let usage = &message["usage"];
        let Some(input) = usage["input_tokens"].as_u64() else {
            return;
        };
        let used = [
            "cache_read_input_tokens",
            "cache_creation_input_tokens",
            "output_tokens",
        ]
        .iter()
        .try_fold(input, |n, key| {
            n.checked_add(usage[*key].as_u64().unwrap_or(0))
        });
        if let Some(used) = used {
            self.last_message = Some((message["model"].as_str().unwrap_or_default().into(), used));
            if let Some(window) = self.window {
                s.context_usage(used, window);
            }
        }
    }
}

impl Protocol for Claude {
    fn launch(&self, command: &mut Command, session: &Session) -> Result<Value> {
        // Restrict tool access to the selected workspace. Never inherit a bypass
        // mode, third-party MCP servers or arbitrary project hooks.
        command.args([
            "-p",
            "--input-format",
            "stream-json",
            "--output-format",
            "stream-json",
            "--verbose",
            "--include-partial-messages",
            "--restricted",
            "--strict-mcp-config",
            "--permission-mode",
            "default",
            "--permission-prompt-tool",
            "stdio",
            "--tools",
            if session.writable {
                "Read,Glob,Grep,Edit,Write"
            } else {
                "Read,Glob,Grep"
            },
        ]);
        if session.query.is_some() {
            command.arg("--no-session-persistence");
        }
        if let Some(model) = &session.model {
            ensure!(valid_model(model), "invalid model id");
            if model != "default" {
                command.arg("--model").arg(model);
            }
        }
        if let Some(level) = &session.effort {
            command.arg("--effort").arg(level);
        }
        if let Some(id) = &session.resume {
            command.arg("--resume").arg(id);
        }
        Ok(json!({"type":"control_request","request_id":"init","request":{"subtype":"initialize"}}))
    }

    fn receive(&mut self, s: &mut Session, frame: Value) -> Result<()> {
        match frame["type"].as_str().context("missing type")? {
            "control_response" if frame["response"]["request_id"] == "init" => {
                ensure!(
                    frame["response"]["subtype"] == "success",
                    "initialization failed"
                );
                if s.query == Some(Query::RateLimits) {
                    return s.send(json!({"type":"control_request","request_id":"limits",
                        "request":{"subtype":"get_usage","skip_behaviors":true}}));
                }
                if s.query == Some(Query::Models) || s.model.is_some() {
                    let options = models(&frame["response"]["response"]["models"]);
                    if s.query == Some(Query::Models) {
                        let default = options
                            .iter()
                            .find(|o| o["model"] == "default")
                            .map(|o| &o["model"]);
                        s.finish_result(json!({"options":options, "defaultModel":default}));
                        return Ok(());
                    }
                    if !options.iter().any(|o| {
                        o["model"].as_str() == s.model.as_deref()
                            && s.effort.as_ref().is_none_or(|v| {
                                o["efforts"]
                                    .as_array()
                                    .is_some_and(|a| a.iter().any(|level| level == v))
                            })
                    }) {
                        s.reject_selection();
                        return Ok(());
                    }
                }
                let prompt = s.prompt.take().context("repeated init")?;
                s.send(
                    json!({"type":"user","session_id":s.resume.as_deref().unwrap_or(""),
                    "parent_tool_use_id":null,"message":{"role":"user","content":prompt}}),
                )?;
            }
            "control_response"
                if s.query == Some(Query::RateLimits)
                    && frame["response"]["request_id"] == "limits" =>
            {
                ensure!(
                    frame["response"]["subtype"] == "success",
                    "usage unavailable"
                );
                s.finish_result(super::super::rate_limits::claude(
                    &frame["response"]["response"],
                ));
            }
            "system" if frame["subtype"] == "init" => {
                s.bind(frame["session_id"].as_str().context("session")?)?;
                if s.report_usage {
                    // Optional, asynchronous. Older CLIs can still report a window on result.
                    let _ = s.send(json!({"type":"control_request","request_id":"context",
                        "request":{"subtype":"get_context_usage"}}));
                }
            }
            "control_response"
                if frame["response"]["request_id"] == "context"
                    && frame["response"]["subtype"] == "success" =>
            {
                let usage = &frame["response"]["response"];
                if let Some(size) = usage["maxTokens"].as_u64().filter(|n| *n > 0) {
                    self.window = Some(size);
                    if let Some(used) = self
                        .last_message
                        .as_ref()
                        .map(|(_, n)| *n)
                        .or_else(|| usage["totalTokens"].as_u64())
                    {
                        s.context_usage(used, size);
                    }
                }
            }
            "control_request" => {
                let req = &frame["request"];
                let summary = if req["subtype"] == "can_use_tool"
                    && matches!(
                        req["tool_name"].as_str(),
                        Some("Read" | "Glob" | "Grep" | "Edit" | "Write")
                    ) {
                    format!("{}\n{}", req["tool_name"].as_str().unwrap(), req["input"])
                } else {
                    String::new()
                };
                s.approve(self, frame, &summary)?;
            }
            "control_cancel_request" => {
                if let Some(id) = s
                    .requests
                    .iter()
                    .find(|(_, r)| r["request_id"] == frame["request_id"])
                    .map(|(k, _)| k.clone())
                {
                    s.requests.remove(&id);
                    s.emit("resolved", json!({"id":id}));
                }
            }
            "stream_event" if frame["parent_tool_use_id"].is_null() => {
                ensure!(
                    s.id.is_some() && frame["session_id"] == json!(s.id),
                    "wrong session"
                );
                let event = &frame["event"];
                if event["type"] == "message_start" {
                    self.streamed.clear();
                    self.message_usage(s, &event["message"]);
                } else if event["type"] == "content_block_delta"
                    && event["delta"]["type"] == "text_delta"
                {
                    let delta = event["delta"]["text"].as_str().context("text delta")?;
                    ensure!(
                        self.streamed.len() + delta.len() <= 256 * 1024,
                        "oversized message"
                    );
                    self.streamed.push_str(delta);
                    s.text(delta)?;
                    self.sent_text |= !delta.is_empty();
                }
            }
            "assistant" | "user" if frame["parent_tool_use_id"].is_null() => {
                ensure!(
                    s.id.is_some() && frame["session_id"] == json!(s.id),
                    "wrong session"
                );
                if frame["type"] == "assistant" && frame["error"].is_null() {
                    self.message_usage(s, &frame["message"]);
                }
                if let Some(blocks) = frame["message"]["content"].as_array() {
                    ensure!(blocks.len() <= 256, "too many content blocks");
                    for block in blocks {
                        match block["type"].as_str() {
                            Some("text")
                                if frame["type"] == "assistant" && frame["error"].is_null() =>
                            {
                                let text = block["text"].as_str().context("text")?;
                                // The CLI also publishes complete assistant blocks. Only
                                // forward the bytes not already delivered as deltas.
                                if self.streamed.starts_with(text) {
                                    self.streamed.drain(..text.len());
                                } else {
                                    s.text(text.strip_prefix(&self.streamed).unwrap_or(text))?;
                                    self.streamed.clear();
                                }
                                self.sent_text |= !text.is_empty();
                            }
                            Some("tool_use") => {
                                let id = block["id"].as_str().context("tool id")?;
                                let name = block["name"].as_str().context("tool name")?;
                                ensure!(
                                    self.tools.len() < 256 && name.len() <= 256 && id.len() <= 256,
                                    "invalid tool"
                                );
                                self.tools.insert(id.into(), name.into());
                                s.step(id, name, "RUNNING");
                            }
                            Some("tool_result") => {
                                let id = block["tool_use_id"].as_str().context("tool id")?;
                                if let Some(name) = self.tools.remove(id) {
                                    s.step(
                                        id,
                                        &name,
                                        if block["is_error"] == true {
                                            "FAILED"
                                        } else {
                                            "SUCCEEDED"
                                        },
                                    );
                                }
                            }
                            _ => {}
                        }
                    }
                }
            }
            "result" => {
                ensure!(
                    s.id.is_none() || frame["session_id"] == json!(s.id),
                    "wrong session"
                );
                if let (Some((model, used)), Some(models)) =
                    (&self.last_message, frame["modelUsage"].as_object())
                {
                    let entry = models.get(model).or_else(|| {
                        if models.len() == 1 {
                            models.values().next()
                        } else {
                            None
                        }
                    });
                    if let Some(size) = entry.and_then(|v| v["contextWindow"].as_u64()) {
                        s.context_usage(*used, size);
                    }
                }
                if frame["stop_reason"] == "interrupted"
                    || frame["terminal_reason"] == "interrupted"
                {
                    s.finish("INTERRUPTED");
                } else if frame["subtype"] == "success" && frame["is_error"] == false {
                    if !self.sent_text {
                        s.text(frame["result"].as_str().unwrap_or_default())?;
                    }
                    s.finish("SUCCEEDED");
                } else if s.stopping && frame["subtype"] == "error_during_execution" {
                    s.finish("INTERRUPTED");
                } else {
                    s.finish("FAILED");
                }
            }
            _ => {}
        }
        Ok(())
    }

    fn decision(&self, frame: &Value, allow: bool) -> Value {
        let response = if allow {
            json!({"behavior":"allow","updatedInput":frame["request"]["input"]})
        } else {
            json!({"behavior":"deny","message":"Permission denied"})
        };
        json!({"type":"control_response","response":{"subtype":"success","request_id":frame["request_id"],"response":response}})
    }

    fn interrupt(&self, _: &Session) -> Value {
        json!({"type":"control_request","request_id":"interrupt","request":{"subtype":"interrupt"}})
    }
}

fn valid_model(id: &str) -> bool {
    id.len() <= 256
        && id.starts_with(|c: char| c.is_ascii_alphanumeric())
        && id
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || b"._:/-[]".contains(&c))
}

fn models(items: &Value) -> Vec<Value> {
    items
        .as_array()
        .into_iter()
        .flatten()
        .take(128)
        .filter_map(|entry| {
            let model = entry["value"].as_str().filter(|id| valid_model(id))?;
            let name = entry["displayName"]
                .as_str()
                .filter(|v| !v.is_empty() && v.len() <= 256)
                .unwrap_or(model);
            let efforts: Vec<_> = entry["supportedEffortLevels"]
                .as_array()
                .into_iter()
                .flatten()
                .filter_map(Value::as_str)
                .filter(|e| valid_effort(e))
                .take(16)
                .collect();
            Some(json!({"model":model, "displayName":name, "efforts":efforts}))
        })
        .collect()
}
