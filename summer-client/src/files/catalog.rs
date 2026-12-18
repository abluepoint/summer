//! Metadata-only App Server connection. Reuse stdio, never cache a project's roots.
use super::{
    overlaps, uuid, validate_root, Claim, Fault, Grant, Operation, DENIED, INVALID, REFUSED,
};
use crate::local::Root;
use anyhow::{ensure, Context, Result};
use rustix::event::{poll, PollFd, PollFlags};
use serde::Deserialize;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{
    io::{Read, Write},
    os::unix::fs::PermissionsExt,
    path::{Path, PathBuf},
    process::{Child, Command, Stdio},
    time::{Duration, Instant},
};

#[derive(Deserialize)]
pub(super) struct Policy {
    enterprise: String,
    owner: String,
    access: String,
    executable: PathBuf,
    home: Option<PathBuf>,
    roots: Vec<PathBuf>,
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
            if c.child.try_wait()?.is_some() {
                self.0 = None;
            }
        }
        if self.0.is_none() {
            let home = policy.home.as_ref().context("缺少 Codex 目录")?;
            let child = Command::new(&policy.executable)
                .args(["app-server", "--listen", "stdio://"])
                .current_dir(home)
                .env("CODEX_HOME", home)
                .stdin(Stdio::piped())
                .stdout(Stdio::piped())
                .stderr(Stdio::null())
                .spawn()?;
            let mut c = Connection {
                child,
                pending: Vec::new(),
                seq: 0,
            };
            let init = c.call(
                "initialize",
                json!({"clientInfo":{"name":"summer_files","version":env!("CARGO_PKG_VERSION")},
                "capabilities":{"experimentalApi":true}}),
                deadline,
            )?;
            ensure!(init.get("result").is_some(), "Codex 初始化失败");
            c.send(json!({"method":"initialized"}))?;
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

struct Connection {
    child: Child,
    pending: Vec<u8>,
    seq: u64,
}

impl Connection {
    fn send(&mut self, frame: Value) -> Result<()> {
        writeln!(
            self.child.stdin.as_mut().context("标准输入已关闭")?,
            "{frame}"
        )?;
        Ok(())
    }

    fn call(&mut self, method: &str, params: Value, deadline: Instant) -> Result<Value> {
        self.seq += 1;
        self.send(json!({"id": self.seq, "method":method, "params":params}))?;
        let out = self.child.stdout.as_mut().context("标准输出已关闭")?;
        let mut buf = [0u8; 16384];
        loop {
            let remaining = deadline.saturating_duration_since(Instant::now());
            ensure!(!remaining.is_zero(), "Codex 查询超时");
            if let Some(i) = self.pending.iter().position(|b| *b == b'\n') {
                let reply: Value = serde_json::from_slice(&self.pending[..i])?;
                self.pending.drain(..=i);
                if reply["id"] == self.seq && reply.get("method").is_none() {
                    return Ok(reply);
                }
                continue;
            }
            ensure!(
                poll(
                    &mut [PollFd::new(out, PollFlags::IN)],
                    remaining.as_millis() as i32
                )? > 0,
                "Codex 查询超时"
            );
            let n = out.read(&mut buf)?;
            ensure!(
                n != 0 && self.pending.len() + n <= 2 * 1024 * 1024,
                "Codex 响应无效"
            );
            self.pending.extend_from_slice(&buf[..n]);
        }
    }
}

impl Drop for Connection {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}
