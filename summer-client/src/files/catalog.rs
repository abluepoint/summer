//! Metadata-only App Server connection. Reuse stdio, never cache a project's roots.
use super::{
    overlaps, uuid, validate_root, Claim, Fault, Grant, Operation, DENIED, INVALID, REFUSED,
};
use crate::codex::Connection;
use crate::local::Root;
use anyhow::{ensure, Context, Result};
use serde::Deserialize;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{
    os::unix::fs::PermissionsExt,
    path::{Path, PathBuf},
    time::{Duration, Instant},
};

#[derive(Deserialize, serde::Serialize, Clone, PartialEq)]
pub struct Policy {
    pub enterprise: String,
    pub owner: String,
    pub access: String,
    pub executable: PathBuf,
    pub home: Option<PathBuf>,
    pub roots: Vec<PathBuf>,
}

fn visible(root: &Path) -> bool {
    !root
        .iter()
        .any(|part| part.as_encoded_bytes().starts_with(b"."))
}

impl Policy {
    pub(super) fn validate(&mut self, sensitive: &[PathBuf]) -> Result<()> {
        if self.home.is_none() {
            self.home = Some(
                PathBuf::from(std::env::var_os("HOME").context("缺少用户目录")?).join(".codex"),
            );
        }
        let home = self.home.as_ref().context("缺少 Codex 目录")?;
        ensure!(
            home.is_absolute()
                && home.is_dir()
                && !self.roots.is_empty()
                && self.executable.is_absolute()
                && self.executable.is_file()
                && self.executable.metadata()?.permissions().mode() & 0o111 != 0
                && matches!(self.access.as_str(), "READ" | "WRITE")
                && !self.owner.trim().is_empty()
                && !self.enterprise.trim().is_empty(),
            "Codex 项目授权配置无效"
        );
        let home = home.canonicalize()?;
        for root in &self.roots {
            validate_root(root)?;
            ensure!(
                visible(root)
                    && !overlaps(root, &home)
                    && !sensitive.iter().any(|p| overlaps(root, p)),
                "Codex 授权目录与私有文件重叠"
            );
        }
        Ok(())
    }
}

#[derive(Default)]
pub(super) struct Catalog(Option<Connection>);

impl Catalog {
    pub(super) fn resolve(
        &mut self,
        policy: &Policy,
        grants: &[Grant],
        cmd: &Claim,
    ) -> Result<Root> {
        let hint = cmd
            .args
            .get("codex")
            .filter(|v| v.is_object())
            .ok_or(DENIED)?;
        ensure!(
            cmd.enterprise == policy.enterprise
                && cmd.actor == policy.owner
                && matches!(
                    cmd.operation,
                    Operation::List | Operation::Preview | Operation::Read | Operation::Add
                )
                && (cmd.operation != Operation::Add
                    || (policy.access == "WRITE" && hint["writable"] == true)),
            DENIED
        );
        let id = uuid(hint["id"].as_str().ok_or(INVALID)?)?;
        ensure!(
            !grants
                .iter()
                .any(|g| g.enterprise == cmd.enterprise && g.project == id),
            DENIED
        );
        let project = self.project(policy, &id).map_err(|_| {
            self.0 = None;
            Fault("RUNTIME_UNAVAILABLE")
        })?;
        ensure!(project["id"] == id, REFUSED);
        for item in project["roots"].as_array().ok_or(REFUSED)? {
            let path = item["path"].as_str().ok_or(REFUSED)?;
            if hint["directorySha256"] != format!("{:x}", Sha256::digest(path.as_bytes())) {
                continue;
            }
            let root = Path::new(path);
            ensure!(
                visible(root)
                    && policy.roots.iter().any(|p| root.starts_with(p))
                    && !grants.iter().any(|g| overlaps(root, &g.root))
                    && root.canonicalize()?.as_os_str() == root.as_os_str(),
                DENIED
            );
            return Root::open(root);
        }
        Err(DENIED.into())
    }

    fn project(&mut self, policy: &Policy, id: &str) -> Result<Value> {
        let deadline = Instant::now() + Duration::from_secs(8);
        if let Some(c) = &mut self.0 {
            if c.exited()? {
                self.0 = None;
            }
        }
        if self.0.is_none() {
            let home = policy.home.as_ref().context("缺少 Codex 目录")?;
            let c = Connection::open(&policy.executable, home, home, "summer_files", deadline)?;
            self.0 = Some(c);
        }
        let reply = self.0.as_mut().context("未连接 Codex")?.call(
            "project/read",
            json!({"projectId":id}),
            deadline,
        )?;
        Ok(reply["result"]["project"].clone())
    }
}
