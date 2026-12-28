//! Launch agents are addressed by the exact user domain, label, plist path,
//! executable and argument vector. A PID in a status file never authorizes stop.
use super::*;
use rustix::fs::{flock, FlockOperation};
use std::{process::Command, thread, time::Duration};

fn domain() -> String {
    format!("gui/{}", rustix::process::getuid().as_raw())
}
fn home() -> Result<PathBuf> {
    Ok(PathBuf::from(std::env::var_os("HOME").context("HOME")?))
}
fn agents() -> Result<PathBuf> {
    Ok(home()?.join("Library/LaunchAgents"))
}
fn plutil(path: &Path) -> Result<Value> {
    let m = path.symlink_metadata()?;
    use std::os::unix::fs::MetadataExt;
    ensure!(
        m.is_file()
            && m.uid() == rustix::process::getuid().as_raw()
            && m.mode() & 0o022 == 0
            && m.len() < 1048576,
        "启动项权限异常"
    );
    let out = Command::new("/usr/bin/plutil")
        .args(["-convert", "json", "-o", "-", "--"])
        .arg(path)
        .output()?;
    ensure!(out.status.success(), "无法读取启动项");
    Ok(serde_json::from_slice(&out.stdout)?)
}
fn trusted(exe: &str) -> bool {
    let p = Path::new(exe);
    std::env::current_exe().is_ok_and(|x| x == p)
        || home().is_ok_and(|h| {
            [h.join("Applications"), PathBuf::from("/Applications")]
                .iter()
                .any(|d| p == d.join("Summer Client.app/Contents/MacOS/summer-client"))
        })
}

pub(super) fn file_profiles(base: &Path, menu: Option<&Path>) -> Vec<PathBuf> {
    let mut paths = vec![base.join("files-ecs.json")];
    if let Some(p) = menu {
        paths.push(p.to_owned());
    }
    if let Ok(dir) = agents() {
        for f in entries(&dir, "plist") {
            if !f
                .file_name()
                .unwrap_or_default()
                .to_string_lossy()
                .starts_with("com.abluepoint.summer-client.files.")
            {
                continue;
            }
            if let Ok(v) = plutil(&f) {
                let args = &v["ProgramArguments"];
                if args[0].as_str().is_some_and(trusted) && args[1] == "files" {
                    if let Some(path) = args[2].as_str() {
                        paths.push(path.into())
                    }
                }
            }
        }
    }
    paths.extend(entries(&base.join("files"), "json"));
    paths.sort();
    paths.dedup();
    paths
}
fn busy(path: &Path) -> bool {
    use std::os::unix::fs::OpenOptionsExt;
    fs::File::options()
        .read(true)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .open(path.with_extension("lock"))
        .is_ok_and(|file| {
            flock(&file, FlockOperation::NonBlockingLockShared)
                == Err(rustix::io::Errno::WOULDBLOCK)
        })
}
pub(super) fn live_status(path: &Path) -> Option<Value> {
    let s = read_json(&path.with_extension("status")).ok()?;
    let pid = i32::try_from(s["pid"].as_i64()?).ok()?;
    (pid > 1
        && busy(path)
        && rustix::process::test_kill_process(rustix::process::Pid::from_raw(pid)?).is_ok())
    .then_some(s)
}

#[derive(Clone)]
pub(super) struct Job {
    path: PathBuf,
    args: Vec<String>,
    label: String,
    base: PathBuf,
    pub log: PathBuf,
    pub auto: bool,
    pub loaded: bool,
    pub pid: Option<u32>,
}
impl Job {
    pub fn inspect(base: &Path, kind: &str, id: &str, path: &Path) -> Result<Self> {
        let label = format!("com.abluepoint.summer-client.{kind}.{id}");
        let log = home()?
            .join("Library/Logs/abluepoint/summer-client")
            .join(format!("{kind}.{id}.log"));
        let mut args = vec![utf(&std::env::current_exe()?)?.to_string(), kind.into()];
        match kind {
            "runtime" => args.push("start".into()),
            "network" => args.push("--profile".into()),
            _ => {}
        }
        args.push(utf(path)?.into());
        let mut j = Self {
            path: path.to_owned(),
            args,
            label,
            base: base.to_owned(),
            log,
            auto: false,
            loaded: false,
            pid: None,
        };
        if !cfg!(target_os = "macos") {
            return Ok(j);
        }
        j.auto = j.plist(true)?.try_exists()?;
        let plist = j.plist(j.auto)?;
        if plist.try_exists()? {
            let v = plutil(&plist)?;
            let exe = v["ProgramArguments"][0]
                .as_str()
                .context("启动项缺少程序")?;
            j.args[0] = exe.into();
            ensure!(
                trusted(exe)
                    && v["Label"] == j.label
                    && v["ProgramArguments"] == json!(j.args)
                    && v.get("Program").is_none()
                    && v.get("UserName").is_none(),
                "启动项归属不符，禁止操作"
            );
        }
        let out = Command::new("/bin/launchctl")
            .args(["print", &j.target()])
            .output()?;
        if out.status.success() {
            let data = String::from_utf8(out.stdout)?;
            let lines = data.lines().map(str::trim).collect::<Vec<_>>();
            let args = lines
                .iter()
                .position(|s| *s == "arguments = {")
                .context("无法核对运行参数")?
                + 1;
            ensure!(
                plist.exists()
                    && lines.contains(&format!("path = {}", utf(&plist)?).as_str())
                    && lines.contains(&format!("program = {}", j.args[0]).as_str())
                    && lines[args..]
                        .iter()
                        .take_while(|s| **s != "}")
                        .copied()
                        .eq(j.args.iter().map(String::as_str)),
                "当前注册的连接归属不符"
            );
            j.loaded = true;
            j.pid = lines
                .iter()
                .find_map(|s| s.strip_prefix("pid = ")?.parse().ok());
        }
        Ok(j)
    }
    pub fn matches(&self, status: &Value) -> bool {
        self.pid.is_some_and(|pid| status["pid"] == pid)
    }
    fn target(&self) -> String {
        format!("{}/{}", domain(), self.label)
    }
    fn plist(&self, auto: bool) -> Result<PathBuf> {
        Ok(if auto {
            agents()?
        } else {
            self.base.join("jobs")
        }
        .join(format!("{}.plist", self.label)))
    }
    fn check_platform(&self) -> Result<()> {
        ensure!(cfg!(target_os = "macos"), "此平台请使用原生服务管理器");
        ensure!(
            self.args[0] == utf(&std::env::current_exe()?)?,
            "请从托管该连接的已安装客户端操作"
        );
        Ok(())
    }
    fn create(&self, auto: bool) -> Result<()> {
        let path = self.plist(auto)?;
        if path.exists() {
            return Ok(());
        }
        let parent = path.parent().context("启动目录无效")?;
        if auto {
            fs::create_dir_all(parent)?;
        } else {
            private_dir(parent, true)?;
        }
        ensure!(parent.canonicalize()? == parent, "启动项路径不安全");
        private_dir(self.log.parent().unwrap(), true)?;
        if self.log.try_exists()? {
            let m = self.log.symlink_metadata()?;
            ensure!(m.is_file(), "日志文件异常")
        }
        let args = &self.args;
        let obj = json!({"Label":self.label,"ProgramArguments":args,"RunAtLoad":true,"KeepAlive":auto,
            "StandardErrorPath":self.log,"StandardOutPath":self.log,"ThrottleInterval":10,"Umask":63});
        let tmp = tempfile::NamedTempFile::new_in(parent)?;
        serde_json::to_writer(tmp.as_file(), &obj)?;
        let converted = Command::new("/usr/bin/plutil")
            .args(["-convert", "xml1", "--"])
            .arg(tmp.path())
            .output()?;
        ensure!(converted.status.success(), "无法写入启动项");
        tmp.persist_noclobber(path)?;
        Ok(())
    }
    pub fn set_auto(&self, enable: bool) -> Result<()> {
        self.check_platform()?;
        ensure!(
            !self.loaded && !busy(&self.path),
            "请先停止连接再切换启动方式"
        );
        if self.auto == enable {
            return Ok(());
        }
        let old = self.plist(self.auto)?;
        self.create(enable)?;
        if old.exists() {
            let saved = private_dir(&self.base.join("backups").join(random_id()?), true)?;
            if fs::rename(&old, saved.join(old.file_name().unwrap())).is_err() {
                fs::remove_file(self.plist(enable)?)?;
                bail!("原启动项无法备份，已取消变更")
            }
        }
        Ok(())
    }
    pub fn stop(&self) -> Result<()> {
        self.check_platform()?;
        if !self.loaded {
            return Ok(());
        }
        let out = Command::new("/bin/launchctl")
            .args(["bootout", &self.target()])
            .output()?;
        ensure!(out.status.success(), "无法停止，请检查系统后台项目权限");
        for _ in 0..100 {
            if !busy(&self.path)
                && !Command::new("/bin/launchctl")
                    .args(["print", &self.target()])
                    .output()?
                    .status
                    .success()
            {
                return Ok(());
            }
            thread::sleep(Duration::from_millis(100))
        }
        bail!("连接尚未完全退出，请稍后刷新")
    }
    pub fn start(&self) -> Result<()> {
        self.check_platform()?;
        ensure!(!busy(&self.path), "连接已运行");
        self.create(self.auto)?;
        let result = Command::new("/bin/launchctl")
            .arg("bootstrap")
            .arg(domain())
            .arg(self.plist(self.auto)?)
            .output()?;
        ensure!(
            result.status.success(),
            "启动未获批准或启动项已存在，请检查登录项与扩展"
        );
        for _ in 0..60 {
            thread::sleep(Duration::from_millis(100));
            if let Some(s) = live_status(&self.path) {
                if s["state"] != "正在连接" {
                    return Ok(());
                }
            }
        }
        let mut j = self.clone();
        j.loaded = true;
        j.stop()?;
        bail!("启动未就绪，已停止新进程，请检查日志")
    }
    pub fn retire(&self) -> Result<()> {
        self.check_platform()?;
        ensure!(!self.loaded && !busy(&self.path), "请先停止连接");
        let file = self.plist(self.auto)?;
        if file.exists() {
            let dir = private_dir(&self.base.join("backups").join(random_id()?), true)?;
            fs::rename(&file, dir.join(file.file_name().unwrap()))?;
        }
        Ok(())
    }
}

// Look at both ends of the loopback socket. Never read another process's arguments or secrets.
pub(super) fn bridge_peer(pid: u32, port: &str) -> Option<(bool, Option<u32>)> {
    if !cfg!(target_os = "macos") || port.parse::<u16>().is_err() {
        return None;
    }
    let addr = format!("127.0.0.1:{port}");
    let result = Command::new("/usr/sbin/lsof")
        .args([
            "-nP",
            "-a",
            "-u",
            &rustix::process::getuid().as_raw().to_string(),
            &format!("-iTCP@{addr}"),
            "-sTCP:LISTEN,ESTABLISHED",
            "-Fpcn",
        ])
        .output()
        .ok()?;
    let output = String::from_utf8(result.stdout).ok()?;
    let listener = crate::runtime::shared_port::owner(port.parse().ok()?).unwrap_or(pid);
    Some(peer(&output, pid, listener, &addr))
}

fn peer(output: &str, pid: u32, listener: u32, addr: &str) -> (bool, Option<u32>) {
    let mut process = 0;
    let mut engine = false;
    let mut listening = false;
    let mut peers = std::collections::HashMap::new();
    let mut connected = vec![];
    for line in output.lines() {
        if let Some(id) = line.strip_prefix('p') {
            process = id.parse().unwrap_or(0);
            engine = false;
        } else if let Some(name) = line.strip_prefix('c') {
            engine = name == "rathole";
        } else if let Some(socket) = line.strip_prefix('n') {
            if process == listener && socket == addr {
                listening = true;
            } else if let Some((local, remote)) = socket.split_once("->") {
                if engine && remote == addr {
                    peers.insert(local, process);
                } else if process == pid && local == addr {
                    connected.push(remote);
                }
            }
        }
    }
    (
        listening,
        connected.iter().find_map(|s| peers.get(s).copied()),
    )
}

#[test]
fn forwarding_requires_matching_peers() {
    let sockets = "p21\ncrathole\nn127.0.0.1:50->127.0.0.1:80\np22\ncsummer-client\nn127.0.0.1:80\nn127.0.0.1:80->127.0.0.1:50";
    assert_eq!(peer(sockets, 22, 22, "127.0.0.1:80"), (true, Some(21)));
    assert_eq!(peer(sockets, 23, 23, "127.0.0.1:80"), (false, None));
    assert_eq!(peer(sockets, 23, 22, "127.0.0.1:80"), (true, None));
}
