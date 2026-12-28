//! The same sequenced command/event protocol runs over loopback TCP and SSE.
//! Retain an unacknowledged batch verbatim across short reconnects.
use super::{execution::Worker, shared_port::Listener, Workspace};
use crate::Status;
use anyhow::{ensure, Context, Result};
use rustix::event::{poll, PollFd, PollFlags};
use serde_json::{json, Value};
use std::{
    collections::VecDeque,
    io::{BufRead, BufReader, Read, Write},
    net::TcpStream,
    sync::mpsc,
    thread,
    time::{Duration, Instant},
};
use subtle::ConstantTimeEq;

const MAX: usize = 8 * 1024 * 1024;
fn read(s: &mut TcpStream) -> Result<Value> {
    let mut size = [0u8; 4];
    s.read_exact(&mut size)?;
    let len = u32::from_be_bytes(size) as usize;
    ensure!((1..=MAX).contains(&len), "invalid packet");
    let mut buf = vec![0; len];
    s.read_exact(&mut buf)?;
    Ok(serde_json::from_slice(&buf)?)
}
fn write(s: &mut TcpStream, bytes: &[u8]) -> Result<()> {
    ensure!(bytes.len() <= MAX, "oversized batch");
    s.write_all(&(bytes.len() as u32).to_be_bytes())?;
    s.write_all(bytes)?;
    Ok(())
}
pub(super) fn client_id() -> Result<String> {
    let mut bytes = [0; 16];
    getrandom::getrandom(&mut bytes).map_err(|_| anyhow::anyhow!("random id"))?;
    bytes[6] = (bytes[6] & 15) | 64;
    bytes[8] = (bytes[8] & 63) | 128;
    summer_client::files::uuid(&format!("{:032x}", u128::from_be_bytes(bytes)))
}

struct Batch {
    bytes: Vec<u8>,
    ack: u64,
}
struct Session {
    worker: Worker,
    client: String,
    session: Option<String>,
    command: u64,
    first: u64,
    queued: VecDeque<Value>,
    pending: Option<Batch>,
    last_ack: Option<u64>,
    sent: Instant,
}
impl Session {
    fn new(ws: &Workspace) -> Result<Self> {
        Ok(Self {
            worker: Worker::new(ws.clone()),
            client: client_id()?,
            session: None,
            command: 0,
            first: 1,
            queued: VecDeque::new(),
            pending: None,
            last_ack: None,
            sent: Instant::now(),
        })
    }
    fn command(&mut self, seq: u64, packet: &Value) -> Result<()> {
        ensure!(seq <= self.command + 1, "command sequence gap");
        if seq <= self.command {
            return Ok(());
        }
        if let Some(response) = self.worker.dispatch(packet)? {
            self.queued.push_back(response)
        }
        self.command = seq;
        Ok(())
    }
    fn batch(&mut self) -> Result<Option<&Batch>> {
        if self.pending.is_none() {
            let mut packets = Vec::new();
            let mut size = 0;
            while packets.len() < 32 {
                let Some(p) = self.queued.pop_front().or_else(|| self.worker.next()) else {
                    break;
                };
                let len = p.to_string().len() + 1;
                ensure!(len < MAX - 512, "invalid event");
                if size + len > MAX - 512 {
                    self.queued.push_front(p);
                    break;
                }
                size += len;
                packets.push(p)
            }
            if packets.is_empty()
                && self.last_ack == Some(self.command)
                && self.sent.elapsed() < Duration::from_secs(8)
            {
                return Ok(None);
            }
            let bytes = serde_json::to_vec(
                &json!({"client":self.client,"session":self.session,"commandAck":self.command,"firstSequence":self.first,"packets":packets}),
            )?;
            ensure!(bytes.len() <= MAX, "invalid batch");
            self.pending = Some(Batch {
                bytes,
                ack: self.first + packets.len() as u64 - 1,
            });
            self.last_ack = Some(self.command);
        }
        Ok(self.pending.as_ref())
    }
    fn acknowledge(&mut self, n: u64) -> Result<()> {
        ensure!(
            self.pending.as_ref().is_some_and(|p| p.ack == n),
            "unexpected ack"
        );
        self.pending = None;
        self.first = n + 1;
        self.sent = Instant::now();
        Ok(())
    }
    fn attach(&mut self, session: &str) -> Result<()> {
        summer_client::files::uuid(session)?;
        ensure!(
            self.session.as_deref().is_none_or(|s| s == session),
            "session changed"
        );
        self.session = Some(session.into());
        self.last_ack = None;
        Ok(())
    }
    fn activity(&self, status: Option<&Status>, last: &mut Option<bool>) -> Result<()> {
        let busy = self.worker.executing();
        if *last != Some(busy) {
            if let Some(st) = status {
                st.publish("在线", busy)?;
            }
            *last = Some(busy)
        }
        Ok(())
    }
    fn exchange(
        &mut self,
        mut s: TcpStream,
        key: &str,
        token: &str,
        status: Option<&Status>,
    ) -> Result<()> {
        s.set_nodelay(true)?;
        s.set_read_timeout(Some(Duration::from_secs(15)))?;
        s.set_write_timeout(Some(Duration::from_secs(15)))?;
        let hello = read(&mut s)?;
        ensure!(
            bool::from(
                key.as_bytes()
                    .ct_eq(hello["key"].as_str().unwrap_or("").as_bytes())
            ),
            "bad key"
        );
        write(
            &mut s,
            &serde_json::to_vec(
                &json!({"client":self.client,"session":self.session,"runtimeToken":token,"provider":self.worker.ws.provider,"projectFiles":self.worker.ws.project_files}),
            )?,
        )?;
        let answer = read(&mut s)?;
        if answer["reset"] == true {
            let mut ws = self.worker.ws.clone();
            ws.threads.clear();
            ws.sampling.clear();
            *self = Self::new(&ws)?;
            return Ok(());
        }
        self.attach(answer["session"].as_str().context("session")?)?;
        let mut activity = None;
        let mut incoming = Instant::now();
        let mut awaiting = None;
        loop {
            self.activity(status, &mut activity)?;
            if awaiting.is_none() {
                if let Some(b) = self.batch()? {
                    write(&mut s, &b.bytes)?;
                    awaiting = Some(Instant::now())
                }
            }
            ensure!(
                incoming.elapsed() < Duration::from_secs(15)
                    && awaiting.is_none_or(|t| t.elapsed() < Duration::from_secs(15)),
                "connection expired"
            );
            let timeout = if self.worker.idle() || awaiting.is_some() {
                100
            } else {
                8
            };
            if poll(&mut [PollFd::new(&s, PollFlags::IN)], timeout)? == 0 {
                continue;
            }
            let msg = read(&mut s)?;
            incoming = Instant::now();
            if let Some(c) = msg.get("command") {
                self.command(c["sequence"].as_u64().context("sequence")?, &c["packet"])?;
            } else if let Some(ack) = msg["ack"].as_u64() {
                self.acknowledge(ack)?;
                awaiting = None;
            } else {
                ensure!(msg["ping"] == true, "invalid control frame")
            }
            ensure!(self.queued.len() <= 64, "event backlog");
        }
    }
}

pub fn bridge(
    listener: Listener,
    ws: Workspace,
    key: &str,
    token: &str,
    status: Option<&Status>,
) -> Result<()> {
    let mut state = Session::new(&ws)?;
    loop {
        let s = listener.accept()?;
        if state.exchange(s, key, token, status).is_err() {
            eprintln!("执行通道已断开，等待重连");
        }
        if let Some(st) = status {
            st.publish("等待连接", state.worker.executing())?
        }
    }
}

fn commands(reader: impl Read, tx: mpsc::SyncSender<(u64, Value)>) -> Result<()> {
    let mut seq = None;
    let mut data = None;
    let mut reader = BufReader::new(reader);
    let mut line = String::new();
    loop {
        line.clear();
        reader
            .by_ref()
            .take((MAX + 1) as u64)
            .read_line(&mut line)?;
        ensure!(
            line.len() <= MAX && line.ends_with('\n'),
            "SSE disconnected"
        );
        let value = line.trim_end();
        if let Some(raw) = value.strip_prefix("id:") {
            seq = Some(raw.trim().parse()?);
        } else if let Some(raw) = value.strip_prefix("data:") {
            data = Some(serde_json::from_str(raw)?);
        } else if value.is_empty() {
            if let Some(packet) = data.take() {
                tx.send((seq.take().context("missing id")?, packet))
                    .map_err(|_| anyhow::anyhow!("receiver stopped"))?;
            }
        }
    }
}

pub fn sse(
    ws: Workspace,
    base: &str,
    auth: &str,
    http: &ureq::Agent,
    stream: &ureq::Agent,
    status: Option<&Status>,
) -> Result<()> {
    let mut state = Session::new(&ws)?;
    loop {
        let result = (|| -> Result<()> {
            let mut request = stream
                .get(&format!("{base}/commands"))
                .set("Authorization", auth)
                .set("Accept", "text/event-stream")
                .set("X-Codex-Client", &state.client);
            if let Some(session) = &state.session {
                request = request.set("X-Codex-Session", session)
            }
            let response = request.call()?;
            ensure!(
                response.status() == 200 && response.content_type() == "text/event-stream",
                "invalid SSE response"
            );
            state.attach(response.header("X-Codex-Session").context("no session")?)?;
            let (tx, rx) = mpsc::sync_channel(32);
            thread::spawn(move || {
                let _ = commands(response.into_reader(), tx);
            });
            let mut activity = None;
            loop {
                state.activity(status, &mut activity)?;
                match rx.recv_timeout(Duration::from_millis(if state.worker.idle() {
                    100
                } else {
                    10
                })) {
                    Ok((id, packet)) => state.command(id, &packet)?,
                    Err(mpsc::RecvTimeoutError::Disconnected) => break,
                    Err(mpsc::RecvTimeoutError::Timeout) => {}
                }
                if let Some(b) = state.batch()? {
                    let r = http
                        .post(&format!("{base}/events"))
                        .set("Authorization", auth)
                        .set("Content-Type", "application/octet-stream")
                        .send_bytes(&b.bytes)?;
                    ensure!(r.status() == 200, "missing ack");
                    state.acknowledge(serde_json::from_reader(r.into_reader().take(128))?)?;
                }
            }
            Ok(())
        })();
        if let Some(st) = status {
            st.publish("等待连接", state.worker.executing())?
        }
        match result
            .as_ref()
            .err()
            .and_then(|e| e.downcast_ref::<ureq::Error>())
        {
            Some(ureq::Error::Status(401 | 403, _)) => anyhow::bail!("运行时授权被拒绝"),
            Some(ureq::Error::Status(409, _)) => state = Session::new(&ws)?,
            _ => {}
        }
        thread::sleep(Duration::from_secs(1));
    }
}
