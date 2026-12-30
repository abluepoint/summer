use super::{images::Images, Workspace};
use serde_json::{json, Value};
use std::path::Path;
use summer_client::files::uuid;

fn exact(p: &Value, keys: &[&str]) -> bool {
    p.as_object()
        .is_some_and(|o| o.len() == keys.len() && keys.iter().all(|k| o.contains_key(*k)))
}
fn output_request(method: &str, p: &Value) -> bool {
    let (key, digest) = if method == "summer/file/read" {
        (
            "fileId",
            p["fileId"]
                .as_str()
                .and_then(|s| s.strip_prefix("file-").or_else(|| s.strip_prefix("input-"))),
        )
    } else {
        (
            "imageId",
            p["imageId"].as_str().and_then(|s| s.strip_prefix("shot-")),
        )
    };
    let valid = digest.is_some_and(|s| {
        s.len() == 64
            && s.bytes()
                .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
    });
    valid
        && (exact(p, &["threadId", "turnId", key])
            || exact(p, &["threadId", "turnId", key, "cursor"]))
        && p.as_object()
            .unwrap()
            .values()
            .all(|v| v.as_str().is_some_and(|s| !s.is_empty()))
}
fn start(ws: &Workspace, p: &Value, images: Option<&Images>) -> bool {
    let sandbox = &p["sandboxPolicy"];
    let policy = match sandbox["type"].as_str() {
        Some("dangerFullAccess") => {
            ws.full
                && sandbox == &json!({"type":"dangerFullAccess"})
                && p["approvalPolicy"] == "never"
        }
        Some("readOnly" | "workspaceWrite") => {
            p["approvalPolicy"] == "on-request"
                && sandbox.get("networkAccess").is_none_or(|v| v == false)
                && sandbox.get("writableRoots").is_none_or(|v| {
                    v.as_array()
                        .is_some_and(|roots| roots.iter().all(|r| ws.path(r).is_some()))
                })
        }
        _ => false,
    };
    policy
        && p["input"].as_array().is_some_and(|items| {
            items.iter().all(|v| v["type"] == "text")
                && match images {
                    Some(img) => !items.is_empty() && img.ready(&p["summerImageCount"]),
                    None => p.get("summerImageCount").is_none(),
                }
        })
}

#[derive(Default)]
pub struct Scope {
    pub opened: Option<String>,
    pub branch: Option<String>,
    pub read: Option<(String, Value)>,
    pub images: Option<Images>,
}
impl Scope {
    pub fn allowed(&self, ws: &Workspace, method: &str, p: &Value) -> bool {
        if !p.is_object() {
            return false;
        }
        if p.get("cwd").is_some_and(|v| ws.path(v).is_none()) {
            return false;
        }
        match method {
            "initialize" | "initialized" | "model/list" | "project/list" | "thread/list" => {
                return true
            }
            "config/read" => return p == &json!({"includeLayers":false}),
            // Only query the runtime's default account. No thread override,
            // reset redemption, account identity or login operations.
            "account/rateLimits/read" => return p == &json!({"excludeResetCreditDetails":true}),
            "thread/start" | "thread/resume" => {
                if p.get("cwd").is_none() || p.get("path").is_some() || p.get("history").is_some() {
                    return false;
                }
                let scoped = matches!(p["sandbox"].as_str(), Some("read-only" | "workspace-write"))
                    && p["approvalPolicy"] == "on-request";
                let full = ws.full
                    && p["sandbox"] == "danger-full-access"
                    && p["approvalPolicy"] == "never";
                if !(scoped || full) {
                    return false;
                }
                if method == "thread/start" {
                    return true;
                }
            }
            "thread/read"
            | "thread/readState/update"
            | "thread/fork"
            | "thread/name/set"
            | "thread/turns/list"
            | "thread/items/list"
            | "turn/start"
            | "turn/interrupt"
            | "thread/items/read"
            | "summer/file/read"
            | "summer/image/screenshot" => {}
            _ => return false,
        }
        let Some(id) = p["threadId"].as_str() else {
            return false;
        };
        let Some(root) = ws.threads.get(id) else {
            return false;
        };
        if !ws.permits(root)
            || p.get("cwd")
                .is_some_and(|c| c.as_str().map(Path::new) != Some(root.as_path()))
        {
            return false;
        }
        match method {
            "thread/readState/update" => self.read.as_ref().is_some_and(|(key, rev)| {
                key == id && rev.as_str().is_some_and(|s| !s.is_empty())
                    && p == &json!({"threadId":key,"expectedRevision":rev,"operation":{"type":"read"}})
            }),
            "thread/fork" => {
                exact(p, &["threadId", "lastTurnId", "cwd", "excludeTurns", "deferGoalContinuation"])
                    && p["excludeTurns"] == true
                    && p["deferGoalContinuation"] == true
                    && ["threadId", "lastTurnId"].iter().all(|k| {
                        p[*k].as_str().is_some_and(|s| uuid(s).as_deref().ok() == Some(s))
                    })
            }
            "thread/name/set" => {
                self.branch.as_deref() == Some(id)
                    && exact(p, &["threadId", "name"])
                    && p["name"].as_str().is_some_and(|s| (1..=100).contains(&s.chars().count()))
            }
            "turn/start" => self.opened.as_deref() == Some(id) && start(ws,p,self.images.as_ref()),
            "turn/interrupt" => self.opened.as_deref() == Some(id),
            "thread/items/read" => {
                exact(p, &["threadId", "turnId", "itemIds"])
                    && p["turnId"].is_string()
                    && p["itemIds"].as_array().is_some_and(|a| {
                        a.len()==1 && a[0].as_str().is_some_and(|s| (1..=256).contains(&s.len()))
                    })
            }
            "summer/file/read" | "summer/image/screenshot" => {
                self.read.as_ref().is_some_and(|(key,_)| key==id) && output_request(method,p)
            }
            _ => true,
        }
    }
}
