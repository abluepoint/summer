//! Read Harness v4 history on the execution host. The projection cache may be
//! blank even after ACP has finished writing a turn. The log is authoritative.
use super::{projects, Workspace};
use anyhow::{ensure, Context, Result};
use rustix::fs::{flock, FlockOperation};
use serde_json::{json, Value};
use std::{
    collections::{HashMap, HashSet},
    fs::{self, File},
    io::{BufRead, BufReader, Read},
    os::unix::fs::{MetadataExt, OpenOptionsExt},
    path::{Path, PathBuf},
    time::SystemTime,
};

#[derive(Clone, Default)]
pub(super) struct Index(HashMap<PathBuf, (SystemTime, u64, u64, Value)>);

fn open(path: &Path) -> Result<File> {
    ensure!(path.canonicalize()? == path, "invalid session path");
    let f = File::options()
        .read(true)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .open(path)?;
    ensure!(f.metadata()?.is_file(), "invalid session file");
    Ok(f)
}

fn busy(folder: &Path) -> bool {
    let path = folder.join("session.lock");
    if !path.exists() {
        return false;
    }
    open(&path).map_or(true, |file| {
        flock(&file, FlockOperation::NonBlockingLockShared).is_err()
    })
}

fn text(parts: &Value) -> String {
    parts
        .as_array()
        .into_iter()
        .flatten()
        .filter(|v| v["type"] == "text")
        .filter_map(|v| v["text"].as_str())
        .collect::<String>()
}

fn read(ws: &Workspace, id: &str, file: File, detail: bool) -> Result<Value> {
    let mut decoder = zstd::Decoder::new(file)?;
    decoder.window_log_max(26)?;
    let mut lines = BufReader::new(decoder.take(128 * 1024 * 1024)).lines();
    let header: Value = serde_json::from_str(&lines.next().context("missing header")??)?;
    ensure!(
        header["type"] == "session"
            && header["version"] == 4
            && header["id"] == id
            && header["delegationDepth"].as_u64().unwrap_or(0) == 0,
        "invalid session"
    );
    let cwd = ws.path(&header["cwd"]).context("unauthorized directory")?;
    ensure!(
        !cwd.iter().any(|s| s.as_encoded_bytes().starts_with(b".")),
        "hidden directory"
    );
    let mut title = String::new();
    let mut updated = 0;
    let mut turns = Vec::new();
    let mut turn = Value::Null;
    let mut model = Value::Null;
    let mut window = None;
    let mut usage = Value::Null;
    for line in lines {
        let event: Value = serde_json::from_str(&line?)?;
        let data = &event["data"];
        if detail && event["type"] == "request/context" {
            window = data["contextWindow"].as_u64().filter(|n| *n > 0);
        }
        let time = event["time"].as_u64().unwrap_or(0);
        match event["type"].as_str() {
            Some("session/title") => {
                if let Some(t) = data["title"].as_str().filter(|t| !t.trim().is_empty()) {
                    title = t.trim().chars().take(256).collect();
                }
            }
            Some("turn/start") => {
                if turn.is_object() && !turn["prompt"].as_str().unwrap_or("").is_empty() && detail {
                    turns.push(turn);
                }
                turn = json!({"number":data["turn"],"started":time,"status":"UNKNOWN","model":model,"prompt":"","text":""});
            }
            Some("user/message") if turn.is_object() && data["source"]["kind"] == "user" => {
                let prompt = text(&data["content"]);
                if !prompt.is_empty() {
                    updated = time;
                    if title.is_empty() {
                        title = prompt.trim().chars().take(80).collect();
                    }
                    let before = turn["prompt"].as_str().unwrap_or("");
                    turn["prompt"] = json!(if before.is_empty() {
                        prompt
                    } else {
                        format!("{before}\n{prompt}")
                    });
                }
            }
            Some("request/context" | "model/selection") if data["model"].is_string() => {
                model = data["model"].clone();
                if turn["status"] == "UNKNOWN" {
                    turn["model"] = model.clone();
                }
            }
            Some("assistant/message") if detail && turn.is_object() => {
                if let (Some(size), Some(used)) = (window, data["usage"]["totalTokens"].as_u64()) {
                    usage = json!({"usedTokens":used,"windowTokens":size});
                }
                let answer = text(&data["message"]["content"]);
                if !answer.is_empty() {
                    let before = turn["text"].as_str().unwrap_or("");
                    turn["text"] = json!(if before.is_empty() {
                        answer
                    } else {
                        format!("{before}\n{answer}")
                    });
                }
            }
            Some("turn/end") if turn.is_object() => {
                turn["ended"] = json!(time);
                turn["status"] = json!(match data["reason"]["kind"].as_str() {
                    Some("completed") => "SUCCEEDED",
                    Some("interrupted" | "aborted") => "INTERRUPTED",
                    Some("error") => "FAILED",
                    _ => "UNKNOWN",
                });
            }
            _ => {}
        }
    }
    if updated == 0 {
        return Ok(Value::Null);
    }
    let running = turn["status"] == "UNKNOWN" && turn["ended"].is_null();
    let mut result =
        json!({"sessionId":id,"cwd":cwd,"title":title,"updatedAt":updated,"openTurn":running});
    if detail {
        if turn["prompt"].as_str().is_some_and(|v| !v.is_empty()) {
            turns.push(turn);
        }
        result["turns"] = Value::Array(turns);
        result["contextUsage"] = usage;
    }
    Ok(result)
}

fn dirs(path: &Path) -> impl Iterator<Item = PathBuf> {
    fs::read_dir(path)
        .into_iter()
        .flatten()
        .flatten()
        .filter(|entry| entry.file_type().is_ok_and(|t| t.is_dir()))
        .map(|e| e.path())
}

fn ids(value: &Value) -> impl Iterator<Item = &str> {
    value
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(Value::as_str)
}

pub(super) fn query(ws: &mut Workspace, params: &Value) -> Result<Value> {
    let p = params.as_object().context("expected parameters")?;
    let requested = if p.is_empty() {
        None
    } else {
        ensure!(p.len() == 1, "unexpected parameters");
        Some(params["sessionId"].as_str().context("invalid session")?)
    };
    let workspace =
        projects::metadata(&ws.home.join("storages/workspace.json"))?.unwrap_or_default();
    let global = &workspace["global"];
    let archived: HashSet<_> = ids(&global["archivedSessionIds"]).collect();
    let grouped: HashSet<_> = ids(&global["workspaceIds"])
        .flat_map(|key| ids(&workspace["tables"]["workspaces"][key]["sessionIds"]))
        .collect();
    let mut rows = Vec::new();
    let root = ws.home.join("sessions");
    if root.exists() {
        ensure!(root.canonicalize()? == root, "invalid root");
    }
    let mut seen = HashSet::new();
    for folder in dirs(&root).flat_map(|dir| dirs(&dir)) {
        let Some(id) = folder.file_name().and_then(|s| s.to_str()) else {
            continue;
        };
        if requested.is_some_and(|v| v != id)
            || archived.contains(id)
            || id.len() > 128
            || !id
                .bytes()
                .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'-' | b'_'))
        {
            continue;
        }
        let path = folder.join("session.v4.jsonl.zstd");
        let Ok(file) = open(&path) else { continue };
        let info = file.metadata()?;
        let stamp = (info.modified()?, info.len(), info.ino());
        seen.insert(path.clone());
        let cached = ws
            .deepseek
            .0
            .get(&path)
            .filter(|(m, n, i, _)| (*m, *n, *i) == stamp && requested.is_none());
        let mut row = if let Some((_, _, _, v)) = cached {
            v.clone()
        } else {
            let Ok(v) = read(ws, id, file, requested.is_some()) else {
                continue;
            };
            if requested.is_none() {
                ws.deepseek
                    .0
                    .insert(path, (stamp.0, stamp.1, stamp.2, v.clone()));
            }
            v
        };
        if ws.path(&row["cwd"]).is_none() {
            continue;
        }
        row["grouped"] = json!(grouped.contains(id));
        row["writerBusy"] = json!(busy(&folder));
        rows.push(row);
    }
    let result = if requested.is_some() {
        ensure!(rows.len() == 1, "unknown session");
        rows.pop().unwrap()
    } else {
        ws.deepseek.0.retain(|p, _| seen.contains(p));
        json!({"sessions":rows})
    };
    ensure!(
        serde_json::to_vec(&result)?.len() < 6 * 1024 * 1024,
        "history too large"
    );
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::super::Provider;
    use super::*;

    #[test]
    fn scopes_and_refreshes_history_without_exposing_context() -> Result<()> {
        let tmp = tempfile::Builder::new().prefix("dsh-test-").tempdir()?;
        let home = tmp.path().canonicalize()?;
        let cwd = home.join("project");
        fs::create_dir(&cwd)?;
        fs::create_dir(home.join("storages"))?;
        let mut ws = Workspace {
            provider: Provider::Deepseek,
            executable: home.join("unused"),
            home: home.clone(),
            roots: vec![cwd.clone()],
            protected: None,
            full: false,
            project_files: false,
            deepseek: Index::default(),
            threads: HashMap::new(),
            sampling: HashSet::new(),
            upload: None,
        };
        let meta = home.join("storages/workspace.json");
        fs::write(
            &meta,
            json!({"global":{"workspaceIds":["w"],"archivedSessionIds":["archived"]},
            "tables":{"workspaces":{"w":{"sessionIds":["session-a"]}}}})
            .to_string(),
        )?;
        let save = |id: &str, root: &Path, blank: bool| -> Result<PathBuf> {
            let folder = home.join("sessions/bucket").join(id);
            fs::create_dir_all(&folder)?;
            let mut rows = vec![json!({"type":"session","id":id,"version":4,"cwd":root})];
            if !blank {
                rows.extend([
                    json!({"type":"turn/start","time":100,"data":{"turn":1}}),
                    json!({"type":"user/message","time":150,"data":{"source":{"kind":"user"},"content":[{"type":"text","text":"hi"}]}}),
                    json!({"type":"user/message","time":160,"data":{"source":{"kind":"runtime-context"},"content":[{"type":"text","text":"private"}]}}),
                    json!({"type":"session/title","data":{"title":"renamed"}}),
                    json!({"type":"request/context","data":{"contextWindow":1000000}}),
                    json!({"type":"assistant/message","data":{"usage":{"totalTokens":15000}}}),
                    json!({"type":"assistant/message","data":{"usage":{"totalTokens":9120},"message":{"content":[{"type":"reasoning","text":"private"},{"type":"text","text":"hello"}]}}}),
                    json!({"type":"turn/end","time":1150,"data":{"reason":{"kind":"completed"}}}),
                ]);
            }
            let body = rows
                .iter()
                .map(Value::to_string)
                .collect::<Vec<_>>()
                .join("\n");
            fs::write(
                folder.join("session.v4.jsonl.zstd"),
                zstd::encode_all(body.as_bytes(), 1)?,
            )?;
            Ok(folder)
        };
        let session = save("session-a", &cwd, false)?;
        save("unassigned", &cwd, false)?;
        save("empty", &cwd, true)?;
        save("archived", &cwd, false)?;
        save("outside", &home, false)?;
        let lock = File::create(session.join("session.lock"))?;
        flock(&lock, FlockOperation::LockExclusive)?;
        let listing = query(&mut ws, &json!({}))?;
        let rows = listing["sessions"].as_array().unwrap();
        assert_eq!(rows.len(), 2);
        assert!(rows
            .iter()
            .any(|r| r["grouped"] == true && r["writerBusy"] == true && r["title"] == "renamed"));
        assert!(!listing.to_string().contains("hello"));
        flock(&lock, FlockOperation::Unlock)?;
        let params = json!({"sessionId":"session-a"});
        let detail = query(&mut ws, &params)?;
        assert_eq!(detail["turns"][0]["prompt"], "hi");
        assert_eq!(detail["turns"][0]["text"], "hello");
        assert_eq!(detail["writerBusy"], false);
        assert_eq!(
            detail["contextUsage"],
            json!({"usedTokens":9120,"windowTokens":1000000})
        );
        assert!(!detail["turns"].to_string().contains("private"));
        assert!(query(&mut ws, &json!({"sessionId":"outside"})).is_err());
        assert!(query(&mut ws, &json!({"sessionId":"session-a","path":"evil"})).is_err());
        fs::write(
            meta,
            json!({"global":{"archivedSessionIds":["archived","session-a"]}}).to_string(),
        )?;
        assert!(query(&mut ws, &params).is_err());
        assert_eq!(
            query(&mut ws, &json!({}))?["sessions"]
                .as_array()
                .unwrap()
                .len(),
            1
        );
        Ok(())
    }
}
