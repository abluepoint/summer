use super::{error_code, Grant, Operation, INVALID, REFUSED};
use crate::local::{self, Root};
use anyhow::{ensure, Result};
use base64::{engine::general_purpose::STANDARD, Engine};
use rustix::fs::{self, AtFlags, Dir, FileType};
use serde_json::{json, Map, Value};
use std::{
    fs::File,
    io::{Read, Seek, SeekFrom},
    os::unix::fs::MetadataExt,
    path::Path,
};

const MARKER: &str = ".summer-project.json";
const MAX_READ: usize = 64 * 1024;

fn marker(root: &Root) -> Result<Value> {
    let mut bytes = Vec::new();
    local::regular(&root.0, MARKER)?
        .take(4097)
        .read_to_end(&mut bytes)?;
    ensure!(bytes.len() <= 4096, REFUSED);
    Ok(serde_json::from_slice(&bytes)?)
}

pub(super) fn check_dynamic(root: &Root, runtime: &str) -> Result<()> {
    // A revoked explicit binding must not silently become a dynamic grant.
    match marker(root) {
        Err(e) if error_code(&e) == "NOT_FOUND" => Ok(()),
        other => {
            let value = other?;
            ensure!(
                value["runtime"]
                    .as_str()
                    .is_some_and(|r| !r.is_empty() && r != runtime),
                REFUSED
            );
            Ok(())
        }
    }
}

pub(super) fn manifest(
    root: &Root,
    grant: &Grant,
    runtime: &str,
    args: &Map<String, Value>,
    create: bool,
) -> Result<String> {
    if create {
        let name = args.get("name").and_then(Value::as_str).ok_or(INVALID)?;
        ensure!(
            !name.chars().any(char::is_control) && (1..=100).contains(&name.trim().chars().count()),
            INVALID
        );
        let data = serde_json::to_vec(&json!({"enterprise": grant.enterprise,
            "runtime": runtime, "project": grant.project, "name": name.trim()}))?;
        ensure!(data.len() <= 4096, INVALID);
        local::add(&root.0, MARKER, &data)?;
        return Ok(name.trim().into());
    }
    let value = marker(root)?;
    let name = value["name"].as_str().ok_or(REFUSED)?;
    ensure!(
        value["enterprise"] == grant.enterprise
            && value["runtime"] == runtime
            && value["project"] == grant.project
            && (1..=100).contains(&name.chars().count()),
        REFUSED
    );
    Ok(name.into())
}

fn info(name: &str, directory: bool, size: u64, seconds: i64, nanos: i64) -> Value {
    json!({"name": name, "directory": directory, "size": size,
        "modified": seconds.saturating_mul(1000).saturating_add(nanos / 1_000_000)})
}

pub(super) fn entries(dir: &File, allowed: fn(&str) -> bool) -> Result<Value> {
    let mut rows = Vec::new();
    for entry in Dir::read_from(dir)? {
        let entry = entry?;
        let Ok(name) = entry.file_name().to_str() else {
            continue;
        };
        if !allowed(name) {
            continue;
        }
        let stat = match fs::statat(dir, name, AtFlags::SYMLINK_NOFOLLOW) {
            Err(rustix::io::Errno::NOENT) => continue,
            other => other?,
        };
        let kind = FileType::from_raw_mode(stat.st_mode);
        let directory = kind == FileType::Directory;
        if directory || (kind == FileType::RegularFile && stat.st_nlink == 1) {
            ensure!(rows.len() < 5000, INVALID);
            rows.push((
                (!directory, name.to_lowercase()),
                info(
                    name,
                    directory,
                    stat.st_size as u64,
                    stat.st_mtime as i64,
                    stat.st_mtime_nsec as i64,
                ),
            ));
        }
    }
    rows.sort_by(|a, b| a.0.cmp(&b.0));
    Ok(Value::Array(rows.into_iter().map(|(_, v)| v).collect()))
}

fn preview<'a>(name: &str, data: &'a [u8]) -> Option<&'a str> {
    let name = name.to_ascii_lowercase();
    let ext = Path::new(&name)
        .extension()
        .and_then(|x| x.to_str())
        .unwrap_or_default();
    if !matches!(name.as_str(), "readme" | "license" | "makefile")
        && !matches!(
            ext,
            "txt"
                | "md"
                | "java"
                | "kt"
                | "py"
                | "js"
                | "ts"
                | "tsx"
                | "jsx"
                | "json"
                | "yaml"
                | "yml"
                | "xml"
                | "html"
                | "css"
                | "csv"
                | "tsv"
                | "sql"
                | "properties"
                | "toml"
                | "go"
                | "rs"
                | "rb"
                | "sh"
                | "log"
        )
    {
        return None;
    }
    let bytes = &data[..data.len().min(MAX_READ)];
    let text = match std::str::from_utf8(bytes) {
        Ok(s) => s,
        Err(e) if data.len() > MAX_READ && e.error_len().is_none() => {
            std::str::from_utf8(&bytes[..e.valid_up_to()]).ok()?
        }
        Err(_) => return None,
    };
    if text
        .chars()
        .any(|ch| ch.is_control() && !matches!(ch, '\t' | '\n' | '\r'))
    {
        return None;
    }
    Some(text.strip_prefix('\u{feff}').unwrap_or(text))
}

pub(super) fn apply_to(
    root: &Root,
    operation: Operation,
    path: &[String],
    args: &Map<String, Value>,
) -> Result<Value> {
    if operation == Operation::List {
        return entries(&root.descend(path)?, local::valid_component);
    }
    let (name, parent) = path.split_last().ok_or(INVALID)?;
    let dir = root.descend(parent)?;
    if operation == Operation::Add {
        let content = args.get("content").and_then(Value::as_str).ok_or(INVALID)?;
        let bytes = STANDARD.decode(content)?;
        ensure!(bytes.len() <= 8 * 1024 * 1024, INVALID);
        local::add(&dir, name, &bytes)?;
    }
    let mut file = local::regular(&dir, name)?;
    let m = file.metadata()?;
    let mut value = info(name, false, m.len(), m.mtime(), m.mtime_nsec());
    match operation {
        Operation::Add => {}
        Operation::Preview => {
            let mut data = Vec::new();
            file.take(MAX_READ as u64 + 1).read_to_end(&mut data)?;
            if let Some(text) = preview(name, &data) {
                value["text"] = json!(text);
                value["truncated"] = json!(data.len() > MAX_READ);
            }
        }
        Operation::Read => {
            let number = |key: &str| args.get(key).and_then(Value::as_u64).ok_or(INVALID);
            let size = number("maxBytes")?;
            let offset = number("offset")?;
            ensure!(
                (1..=MAX_READ as u64).contains(&size) && offset <= i64::MAX as u64,
                INVALID
            );
            file.seek(SeekFrom::Start(offset))?;
            let mut data = Vec::new();
            file.take(size + 1).read_to_end(&mut data)?;
            value["more"] = json!(data.len() > size as usize);
            data.truncate(size as usize);
            value["content"] = json!(STANDARD.encode(data));
        }
        _ => return Err(INVALID.into()),
    }
    Ok(value)
}
