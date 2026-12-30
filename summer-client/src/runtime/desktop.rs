//! Desktop state belongs to this device. Never send account credentials or
//! unfiltered settings to Summer.
use super::Workspace;
use anyhow::{ensure, Context, Result};
use rusqlite::{params, Connection, OpenFlags, TransactionBehavior};
use rustix::fs::{flock, open, FlockOperation, Mode, OFlags};
use serde_json::{json, Value};
use std::{
    collections::HashMap,
    io::{Read, Seek, SeekFrom},
    os::unix::fs::OpenOptionsExt,
    path::{Path, PathBuf},
    time::{Duration, Instant},
};
use summer_client::{codex, files};

// thread/read doesn't replay thread/tokenUsage/updated. Inspect only the
// admitted thread's own rollout, never a path supplied by the peer.
pub fn context_usage(home: &Path, thread: &Value) -> Option<Value> {
    let id = thread["id"].as_str()?;
    let path = Path::new(thread["path"].as_str()?);
    if files::uuid(id).ok()? != id || !path.starts_with(home.join("sessions")) {
        return None;
    }
    let path = if path.extension()? == "jsonl" && !path.exists() {
        path.with_extension("jsonl.zst")
    } else {
        path.to_path_buf()
    };
    let name = path.file_name()?.to_str()?;
    let compressed = name.ends_with(".zst");
    if !name
        .strip_suffix(".zst")
        .unwrap_or(name)
        .ends_with(&format!("-{id}.jsonl"))
        || path.canonicalize().ok()?.as_os_str() != path.as_os_str()
    {
        return None;
    }
    let mut file = std::fs::File::options()
        .read(true)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .open(path)
        .ok()?;
    let meta = file.metadata().ok()?;
    if !meta.is_file() {
        return None;
    }
    const TAIL: u64 = 1024 * 1024;
    let mut tail = Vec::new();
    let truncated = if compressed {
        // Older sessions are compressed in place. Limit both decoder memory
        // and work per read, retaining only the end of the stream.
        let mut decoder = zstd::Decoder::new(file).ok()?;
        decoder.window_log_max(26).ok()?;
        let mut blocks = 0;
        loop {
            if tail.len() >= 2 * TAIL as usize {
                tail.drain(..TAIL as usize);
            }
            if decoder.by_ref().take(TAIL).read_to_end(&mut tail).ok()? < TAIL as usize {
                break;
            }
            blocks += 1;
            if blocks > 128 {
                return None;
            }
        }
        blocks >= 2
    } else {
        let start = meta.len().saturating_sub(TAIL);
        file.seek(SeekFrom::Start(start)).ok()?;
        file.take(TAIL).read_to_end(&mut tail).ok()?;
        start > 0
    };
    let mut lines = tail.split(|b| *b == b'\n');
    if truncated {
        lines.next();
    }
    lines.rev().find_map(|line| {
        let line = std::str::from_utf8(line).ok()?;
        if !line.contains(r#""token_count""#) {
            return None;
        }
        let event: Value = serde_json::from_str(line).ok()?;
        if event["type"] != "event_msg" || event["payload"]["type"] != "token_count" {
            return None;
        }
        let info = &event["payload"]["info"];
        let used = info["last_token_usage"]["total_tokens"].as_u64()?;
        let size = info["model_context_window"].as_u64().filter(|n| *n > 0)?;
        Some(json!({"usedTokens":used,"windowTokens":size}))
    })
}

pub fn busy(home: &Path, thread: &str) -> bool {
    if files::uuid(thread).as_deref().ok() != Some(thread) {
        return false;
    }
    let path = home
        .join("thread-writer-locks")
        .join(format!("{thread}.lock"));
    open(
        path,
        OFlags::RDONLY | OFlags::NOFOLLOW | OFlags::NONBLOCK | OFlags::CLOEXEC,
        Mode::empty(),
    )
    .is_ok_and(|fd| {
        matches!(
            flock(fd, FlockOperation::NonBlockingLockShared),
            Err(rustix::io::Errno::AGAIN)
        )
    })
}

pub fn active(home: &Path, threads: &HashMap<String, PathBuf>) -> Result<Value> {
    let file = home.join("sqlite/codex.db");
    let mut ids = vec![];
    if file.is_file() {
        let db = Connection::open_with_flags(
            file,
            OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_NOFOLLOW,
        )?;
        db.busy_timeout(Duration::from_secs(1))?;
        if db.query_row("SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE name='active_chat_turns' AND type='table')",[],|row|row.get::<_,bool>(0))? {
            let mut q = db.prepare("SELECT DISTINCT thread_id FROM active_chat_turns")?;
            for row in q.query_map([], |r| r.get::<_, String>(0))? {
                let id = row?;
                if threads.contains_key(&id) {
                    ids.push(id)
                }
            }
        }
    }
    Ok(json!({"ids":ids}))
}

struct Pins {
    keys: Vec<String>,
    aliases: HashMap<String, String>,
}
fn settings(db: &Connection, home: &Path) -> Result<Pins> {
    let get = |k: &str| -> rusqlite::Result<String> {
        db.query_row(
            "SELECT value FROM settings WHERE scope='global' AND key=?1",
            [k],
            |r| r.get(0),
        )
    };
    let hosts: Value =
        serde_json::from_str(&get("app-server-project-id-by-legacy-project-id-by-host")?)?;
    let aliases = serde_json::from_value(hosts[format!("local:{}", home.display())].clone())?;
    let keys = match get("pinned-project-ids") {
        Err(rusqlite::Error::QueryReturnedNoRows) => vec![],
        v => serde_json::from_str(&v?)?,
    };
    Ok(Pins { keys, aliases })
}
fn open_settings(home: &Path, write: bool) -> Result<Connection> {
    let mode = if write {
        OpenFlags::SQLITE_OPEN_READ_WRITE
    } else {
        OpenFlags::SQLITE_OPEN_READ_ONLY
    };
    let db = Connection::open_with_flags(
        home.join(".codex-global-state.sqlite"),
        mode | OpenFlags::SQLITE_OPEN_NOFOLLOW,
    )?;
    db.busy_timeout(Duration::from_millis(if write { 1000 } else { 100 }))?;
    Ok(db)
}
pub fn pins(home: &Path) -> Result<HashMap<String, usize>> {
    let p = settings(&open_settings(home, false)?, home)?;
    Ok(p.keys
        .iter()
        .enumerate()
        .filter_map(|(i, k)| p.aliases.get(k).map(|id| (id.clone(), i)))
        .collect())
}
pub fn pin(home: &Path, project: &str, pinned: bool) -> Result<Value> {
    let mut db = open_settings(home, true)?;
    let tx = db.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let mut p = settings(&tx, home)?;
    let old = p.keys.len();
    p.keys
        .retain(|k| p.aliases.get(k).is_none_or(|v| v != project));
    if (old != p.keys.len()) != pinned {
        if pinned {
            let mut matches = p.aliases.iter().filter(|(_, id)| id.as_str() == project);
            let key = matches.next().context("unmapped project")?.0.clone();
            ensure!(matches.next().is_none(), "ambiguous project");
            p.keys.insert(0, key);
        }
        tx.execute("INSERT INTO settings(scope,key,value) VALUES ('global','pinned-project-ids',?1) ON CONFLICT(scope,key) DO UPDATE SET value=excluded.value",params![serde_json::to_string(&p.keys)?])?;
        tx.commit()?;
    }
    Ok(json!({"pinned":pinned}))
}

pub fn suggest(ws: &Workspace, thread: &str, turn: &str, cwd: &Path) -> Result<Value> {
    let until = Instant::now() + Duration::from_secs(24);
    let mut rpc = codex::Connection::open(
        &ws.executable,
        &ws.home,
        ws.cwd(),
        "summer_development",
        until,
    )?;
    let mut call = |m, p| -> Result<Value> { Ok(rpc.call(m, p, until)?["result"].take()) };
    ensure!(
        call("account/read", json!({}))?["account"]["type"] == "chatgpt",
        "account"
    );
    let auth = call(
        "getAuthStatus",
        json!({"includeToken":true,"refreshToken":false}),
    )?;
    ensure!(auth["authMethod"] == "chatgpt", "account");
    let token = auth["authToken"]
        .as_str()
        .filter(|s| !s.is_empty())
        .context("auth")?;
    let response = files::http(None, Duration::from_secs(10))?
        .get("https://chatgpt.com/backend-api/wham/predictions/config")
        .set("Authorization", &format!("Bearer {token}"))
        .set("Accept", "application/json")
        .call()?;
    ensure!(response.status() == 200, "predictions unavailable");
    let cfg: Value =
        serde_json::from_reader(std::io::Read::take(response.into_reader(), 2 * 1024 * 1024))?;
    ensure!(cfg["is_enabled"] == true, "disabled");
    let base = cfg["prompt"].as_str().context("missing prompt")?;
    let prompt = cfg["prompt_with_schema"]
        .as_str()
        .filter(|s| !s.trim().is_empty())
        .map(str::to_owned)
        .unwrap_or_else(|| {
            format!("{base}\n\nReturn only JSON matching this schema: ")
                + r#"{"type":"object","properties":{"suggestion":{"type":["string","null"]}},"required":["suggestion"],"additionalProperties":false}"#
        });
    let resumed = call(
        "thread/resume",
        json!({"threadId":thread,"excludeTurns":true,"cwd":cwd,"sandbox":"read-only","approvalPolicy":"on-request"}),
    )?;
    ensure!(
        resumed["thread"]["id"] == thread
            && resumed["thread"]["cwd"] == json!(cwd)
            && !cfg["unsupported_models"]
                .as_array()
                .is_some_and(|m| m.contains(&resumed["model"])),
        "stale thread"
    );
    let mut p = json!({"threadId":thread,"expectedTurnId":turn,"threadSource":"composer_predictions","turnTrigger":"composer_predictions","disableMcp":true,"prompt":prompt});
    if let Some(e) = cfg["prediction_reasoning_effort"].as_str() {
        p["effort"] = json!(e)
    }
    let v = call("thread/sample", p)?;
    ensure!(v["sourceTurnId"] == turn, "stale suggestion");
    Ok(json!({"sourceTurnId":turn,"text":v["text"]}))
}

#[cfg(test)]
mod context_tests {
    use super::*;

    #[test]
    fn only_uses_the_last_request_in_the_admitted_rollout() -> Result<()> {
        let tmp = tempfile::tempdir()?;
        let home = tmp.path().canonicalize()?;
        let id = "dc7bc236-7365-4a92-9a25-54fc64ab7a20";
        let folder = home.join("sessions");
        std::fs::create_dir(&folder)?;
        let path = folder.join(format!("rollout-test-{id}.jsonl"));
        let event = |used| {
            json!({"type":"event_msg","payload":{"type":"token_count","info":{
                "last_token_usage":{"total_tokens":used},"total_token_usage":{"total_tokens":3000000},
                "model_context_window":950000
            }}})
        };
        std::fs::write(&path, format!("{}\n{}\n{{", event(700000), event(369000)))?;
        let thread = json!({"id":id,"path":path});
        assert_eq!(
            context_usage(&home, &thread),
            Some(json!({"usedTokens":369000,"windowTokens":950000}))
        );
        assert_eq!(context_usage(&folder, &thread), None);
        let archive = path.with_extension("jsonl.zst");
        std::fs::write(&archive, zstd::encode_all(std::fs::File::open(&path)?, 1)?)?;
        let outside = home.join("outside");
        std::fs::rename(&path, &outside)?;
        assert_eq!(
            context_usage(&home, &thread),
            Some(json!({"usedTokens":369000,"windowTokens":950000}))
        );
        std::os::unix::fs::symlink(outside, path)?;
        assert_eq!(context_usage(&home, &thread), None);
        Ok(())
    }
}
