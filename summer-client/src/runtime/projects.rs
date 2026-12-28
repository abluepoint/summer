//! Discover native projects on the execution host. The execution allow-list
//! limits which records may leave this client; it is not a project catalog.
use super::{Provider, Workspace};
use anyhow::{ensure, Context, Result};
use serde_json::Value;
use std::{collections::BTreeSet, fs, io::Read, os::unix::fs::OpenOptionsExt, path::Path};

const MAX_METADATA: u64 = 16 * 1024 * 1024;

pub(super) fn metadata(path: &Path) -> Result<Option<Value>> {
    if !path.try_exists()? {
        return Ok(None);
    }
    ensure!(
        path.canonicalize()? == path,
        "invalid project metadata path"
    );
    let file = fs::OpenOptions::new()
        .read(true)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .open(path)?;
    let info = file.metadata()?;
    ensure!(
        info.is_file() && info.len() <= MAX_METADATA,
        "invalid project metadata"
    );
    Ok(Some(serde_json::from_reader(file.take(MAX_METADATA))?))
}

pub(super) fn directories(ws: &Workspace) -> Result<Vec<String>> {
    let mut paths = BTreeSet::new();
    let mut add = |path: &str| {
        let dir = Path::new(path);
        if path.len() <= 4096
            && !path.chars().any(char::is_control)
            && !dir.iter().any(|s| s.as_encoded_bytes().starts_with(b"."))
            && ws.permits(dir)
        {
            paths.insert(path.to_owned());
        }
    };
    match ws.provider {
        Provider::Claude => {
            let home = ws.home.parent().context("missing user home")?;
            if let Some(config) = metadata(&home.join(".claude.json"))? {
                if let Some(projects) = config["projects"].as_object() {
                    for path in projects.keys() {
                        add(path);
                    }
                }
            }
            // Never reverse the lossy directory-name encoding, or read chat logs.
            let root = ws.home.join("projects");
            if root.try_exists()? && root.canonicalize()? == root {
                for entry in fs::read_dir(root)? {
                    let entry = entry?;
                    if !entry.file_type()?.is_dir() {
                        continue;
                    }
                    if let Some(index) = metadata(&entry.path().join("sessions-index.json"))? {
                        if let Some(path) = index["originalPath"].as_str() {
                            add(path);
                        }
                        for item in index["entries"].as_array().into_iter().flatten() {
                            if let Some(path) = item["projectPath"].as_str() {
                                add(path);
                            }
                        }
                    }
                }
            }
        }
        Provider::Deepseek => {
            if let Some(index) = metadata(&ws.home.join("storages/workspace.json"))? {
                let ids = index["global"]["workspaceIds"]
                    .as_array()
                    .context("missing workspace ids")?;
                let workspaces = index["tables"]["workspaces"]
                    .as_object()
                    .context("missing workspaces")?;
                for id in ids.iter().filter_map(Value::as_str) {
                    let Some(row) = workspaces.get(id) else {
                        continue;
                    };
                    // 0.4 stores local directories on the workspace's default
                    // environment. Never scan unrelated or retired environments.
                    if let Some(environment) = row["defaultEnvironmentId"].as_str() {
                        let resources = &index["tables"]["environments"][environment]["resources"];
                        for item in resources.as_array().into_iter().flatten() {
                            if item["kind"] == "dir" {
                                if let Some(path) = item["path"].as_str() {
                                    add(path);
                                }
                            }
                        }
                    } else if let Some(path) = row["path"].as_str() {
                        add(path);
                    }
                }
            }
        }
        Provider::Codex => anyhow::bail!("use the Codex project API"),
    }
    Ok(paths.into_iter().collect())
}
