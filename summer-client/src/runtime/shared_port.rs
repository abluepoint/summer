//! A direct bridge keeps its own worker, credentials, launch job and resumable session.
//! One job accepts for the port. It peeks at the first frame, then passes the original
//! TCP socket to the matching job. Only Session::exchange consumes and authenticates
//! that frame. No task, credential or replay state is transferred between jobs.
use anyhow::{ensure, Context, Result};
use rustix::{
    event::{poll, PollFd, PollFlags},
    fs::{flock, FlockOperation},
    io::{fcntl_setfd, Errno, FdFlags},
    net::{
        connect_unix, recvmsg, sendmsg, socket, AddressFamily, RecvAncillaryBuffer,
        RecvAncillaryMessage, RecvFlags, SendAncillaryBuffer, SendAncillaryMessage, SendFlags,
        SocketAddrUnix, SocketType,
    },
    process::getuid,
};
use sha2::{Digest, Sha256};
use std::{
    fs::{self, File},
    io::{IoSlice, IoSliceMut, Write},
    net::{Ipv4Addr, TcpListener, TcpStream},
    os::unix::{
        fs::{DirBuilderExt, FileTypeExt, MetadataExt, OpenOptionsExt},
        io::AsFd,
        net::{UnixListener, UnixStream},
    },
    path::{Path, PathBuf},
    sync::Arc,
    thread,
    time::{Duration, Instant},
};

pub(super) enum Listener {
    Exclusive(TcpListener),
    Shared {
        inbox: UnixListener,
        _registration: File,
        port: u16,
    },
}

// AF_UNIX paths on macOS are limited to 104 bytes. Use a short private directory
// independent of the length of HOME or the app's installation path.
fn directory(port: u16) -> PathBuf {
    PathBuf::from(format!("/tmp/summer-bridge-{}-{port}", getuid().as_raw()))
}

fn check_dir(dir: &Path) -> Result<()> {
    let meta = dir.symlink_metadata()?;
    ensure!(
        meta.is_dir() && meta.uid() == getuid().as_raw() && meta.mode() & 0o077 == 0,
        "运行时通信目录权限不安全"
    );
    Ok(())
}

fn lock_file(path: &Path) -> Result<File> {
    let file = File::options()
        .read(true)
        .write(true)
        .create(true)
        .truncate(false)
        .mode(0o600)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .open(path)?;
    let meta = file.metadata()?;
    ensure!(
        meta.is_file()
            && meta.uid() == getuid().as_raw()
            && meta.mode() & 0o077 == 0
            && meta.nlink() == 1,
        "运行时锁文件无效"
    );
    Ok(file)
}

fn route(dir: &Path, key: &str) -> PathBuf {
    // Never use the wire key itself as a filename.
    dir.join(format!("{:x}", Sha256::digest(key.as_bytes())))
}

pub(crate) fn owner(port: u16) -> Option<u32> {
    let dir = directory(port);
    check_dir(&dir).ok()?;
    let path = dir.join("listener");
    let file = File::options()
        .read(true)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .open(&path)
        .ok()?;
    if flock(&file, FlockOperation::NonBlockingLockShared) != Err(Errno::WOULDBLOCK) {
        return None;
    }
    let pid = summer_client::private(&path)
        .ok()?
        .trim()
        .parse::<i32>()
        .ok()?;
    if pid <= 1 {
        return None;
    }
    rustix::process::test_kill_process(rustix::process::Pid::from_raw(pid)?).ok()?;
    Some(pid as u32)
}

impl Listener {
    pub(super) fn join(port: u16, key: &str) -> Result<Self> {
        let dir = directory(port);
        match fs::DirBuilder::new().mode(0o700).create(&dir) {
            Err(e) if e.kind() != std::io::ErrorKind::AlreadyExists => return Err(e.into()),
            _ => {}
        }
        check_dir(&dir)?;
        let path = route(&dir, key);
        let registration = lock_file(&path.with_extension("lock"))?;
        flock(&registration, FlockOperation::NonBlockingLockExclusive)
            .context("该端口已有使用相同凭据的运行时")?;
        // A stopped launchd job may have left a socket behind.
        if let Ok(meta) = path.symlink_metadata() {
            ensure!(meta.file_type().is_socket(), "运行时通信路径异常");
            fs::remove_file(&path)?;
        }
        let inbox = UnixListener::bind(&path)?;
        let election = lock_file(&dir.join("listener"))?;
        // Followers wait in the kernel. Stopping the acceptor does not close any
        // connections already handed off to a different job.
        thread::Builder::new()
            .name("runtime-listener".into())
            .spawn(move || {
                if let Err(e) = serve(port, dir, election) {
                    eprintln!("运行时监听失败: {e}");
                    std::process::exit(1);
                }
            })?;
        let deadline = Instant::now() + Duration::from_secs(3);
        while owner(port).is_none() {
            ensure!(Instant::now() < deadline, "共享监听未就绪");
            thread::sleep(Duration::from_millis(20));
        }
        Ok(Self::Shared {
            inbox,
            _registration: registration,
            port,
        })
    }

    pub(super) fn accept(&self) -> Result<TcpStream> {
        let (inbox, port) = match self {
            Self::Exclusive(listener) => return Ok(listener.accept()?.0),
            Self::Shared { inbox, port, .. } => (inbox, *port),
        };
        loop {
            let (local, _) = inbox.accept()?;
            // A sender may have exited mid-handoff. Ignore that socket only.
            if let Ok(tcp) = receive(local, port) {
                return Ok(tcp);
            }
        }
    }
}

fn receive(mut local: UnixStream, port: u16) -> Result<TcpStream> {
    ensure!(
        poll(&mut [PollFd::new(&local, PollFlags::IN)], 1000)? != 0,
        "等待连接移交超时"
    );
    let mut space = [0; rustix::cmsg_space!(ScmRights(1))];
    let mut control = RecvAncillaryBuffer::new(&mut space);
    let mut byte = [0u8];
    let result = recvmsg(
        &local,
        &mut [IoSliceMut::new(&mut byte)],
        &mut control,
        RecvFlags::empty(),
    )?;
    ensure!(result.bytes == 1 && byte == [1], "连接移交中断");
    let fd = control
        .drain()
        .find_map(|message| match message {
            RecvAncillaryMessage::ScmRights(mut rights) => rights.next(),
            _ => None,
        })
        .context("缺少执行连接")?;
    fcntl_setfd(&fd, FdFlags::CLOEXEC)?;
    let tcp = TcpStream::from(fd);
    ensure!(
        tcp.local_addr()? == (Ipv4Addr::LOCALHOST, port).into()
            && tcp.peer_addr()?.ip().is_loopback(),
        "仅接受本机环回连接"
    );
    local.write_all(&[1])?;
    Ok(tcp)
}

fn serve(port: u16, dir: PathBuf, mut election: File) -> Result<()> {
    flock(&election, FlockOperation::LockExclusive)?;
    election.set_len(0)?;
    let addr = (Ipv4Addr::LOCALHOST, port);
    let mut bound = TcpListener::bind(addr);
    // On process exit the previous owner's lock can close before its listener.
    for _ in 0..25 {
        if !matches!(&bound, Err(e) if e.kind() == std::io::ErrorKind::AddrInUse) {
            break;
        }
        thread::sleep(Duration::from_millis(20));
        bound = TcpListener::bind(addr);
    }
    let listener = bound.context("端口已被其他程序占用")?;
    writeln!(election, "{}", std::process::id())?;
    let dir = Arc::new(dir);
    for incoming in listener.incoming() {
        let Ok(tcp) = incoming else {
            thread::sleep(Duration::from_millis(50));
            continue;
        };
        // Bound both the number and lifetime of incomplete handshakes.
        if Arc::strong_count(&dir) > 16 {
            continue;
        }
        let routes = dir.clone();
        let _ = thread::Builder::new()
            .name("runtime-hello".into())
            .spawn(move || {
                let _ = dispatch(tcp, &routes);
            });
    }
    Ok(())
}

fn dispatch(tcp: TcpStream, dir: &Path) -> Result<()> {
    // The only field in the first server frame is a 64-character key. Peek so
    // even a misdirected socket must pass the destination's constant-time check.
    const MAX_HELLO: usize = 1024;
    let mut buf = [0; MAX_HELLO + 4];
    let deadline = Instant::now() + Duration::from_secs(3);
    let hello: serde_json::Value = loop {
        let remaining = deadline.saturating_duration_since(Instant::now());
        ensure!(!remaining.is_zero(), "握手超时");
        tcp.set_read_timeout(Some(remaining))?;
        let n = tcp.peek(&mut buf)?;
        ensure!(n > 0, "连接已关闭");
        if n >= 4 {
            let len = u32::from_be_bytes(buf[..4].try_into()?) as usize;
            ensure!((1..=MAX_HELLO).contains(&len), "握手长度无效");
            if n >= len + 4 {
                break serde_json::from_slice(&buf[4..4 + len])?;
            }
        }
        thread::sleep(Duration::from_millis(5));
    };
    let key = hello["key"]
        .as_str()
        .filter(|k| k.len() == 64)
        .context("握手无效")?;
    // A full queue for one credential must not tie up all the handshake slots.
    let out = UnixStream::from(socket(AddressFamily::UNIX, SocketType::STREAM, None)?);
    fcntl_setfd(&out, FdFlags::CLOEXEC)?;
    out.set_nonblocking(true)?;
    connect_unix(&out, &SocketAddrUnix::new(route(dir, key))?)?;

    let mut space = [0; rustix::cmsg_space!(ScmRights(1))];
    let mut control = SendAncillaryBuffer::new(&mut space);
    let fds = [tcp.as_fd()];
    ensure!(
        control.push(SendAncillaryMessage::ScmRights(&fds)),
        "无法传递连接"
    );
    sendmsg(
        &out,
        &[IoSlice::new(&[1])],
        &mut control,
        SendFlags::empty(),
    )?;
    // Keep the sender's descriptor alive until the receiver owns the socket.
    poll(&mut [PollFd::new(&out, PollFlags::IN)], 1000)?;
    Ok(())
}
