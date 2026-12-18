use anyhow::{ensure, Context, Result};
use rustix::event::{poll, PollFd, PollFlags};
use serde_json::{json, Value};
use std::{
    io::{Read, Write},
    path::Path,
    process::{Child, Command, Stdio},
    time::Instant,
};

pub fn spawn(executable: &Path, home: &Path, cwd: &Path) -> Result<Child> {
    Ok(Command::new(executable)
        .args(["app-server", "--listen", "stdio://"])
        .current_dir(cwd)
        .env("CODEX_HOME", home)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()?)
}
pub struct Connection {
    child: Child,
    pending: Vec<u8>,
    seq: u64,
}

impl Connection {
    pub fn open(
        executable: &Path,
        home: &Path,
        cwd: &Path,
        name: &str,
        deadline: Instant,
    ) -> Result<Self> {
        let child = spawn(executable, home, cwd)?;
        let mut c = Connection {
            child,
            pending: Vec::new(),
            seq: 0,
        };
        let init = c.call(
            "initialize",
            json!({"clientInfo":{"name":name,"version":env!("CARGO_PKG_VERSION")},
                "capabilities":{"experimentalApi":true}}),
            deadline,
        )?;
        ensure!(init.get("result").is_some(), "Codex 初始化失败");
        c.send(json!({"method":"initialized"}))?;
        Ok(c)
    }
    pub fn exited(&mut self) -> Result<bool> {
        Ok(self.child.try_wait()?.is_some())
    }

    fn send(&mut self, frame: Value) -> Result<()> {
        writeln!(
            self.child.stdin.as_mut().context("标准输入已关闭")?,
            "{frame}"
        )?;
        Ok(())
    }

    pub fn call(&mut self, method: &str, params: Value, deadline: Instant) -> Result<Value> {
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
