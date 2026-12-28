//! Desktop state belongs to this device. Never send account credentials or
//! unfiltered settings to Summer.
use super::Workspace;
use anyhow::{ensure, Context, Result};
use rusqlite::{params, Connection, OpenFlags, TransactionBehavior};
use rustix::fs::{flock, open, FlockOperation, Mode, OFlags};
use serde_json::{json, Value};
use std::{
    collections::HashMap,
    path::{Path, PathBuf},
    time::{Duration, Instant},
};
use summer_client::{codex, files};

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
