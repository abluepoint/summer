#!/usr/bin/env python3
"""Configure and report a local Codex App Server to a Summer runtime connection."""

import argparse
from contextlib import contextmanager
import fcntl
import getpass
import ipaddress
import json
import os
from pathlib import Path
from queue import Empty, Queue
import re
import shutil
import signal
import stat
import subprocess
from tempfile import NamedTemporaryFile
from threading import Thread, Event
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, HTTPSHandler, ProxyHandler, Request, build_opener
import ssl
from uuid import UUID
import warnings

TIMEOUT = 10
DEFAULT_INTERVAL = 30
DEFAULT_REGISTRY = Path("~/Library/Application Support/abluepoint/summer-dev/runtime-environments.json")


class ConfigurationError(ValueError):
    """An error message safe to display without including user input."""


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def check_address(address):
    parsed = urlsplit(address)
    hostname = parsed.hostname
    is_loopback = hostname == "localhost"
    if hostname and not is_loopback:
        try:
            is_loopback = ipaddress.ip_address(hostname).is_loopback
        except ValueError:
            pass
    if (not hostname or parsed.username is not None or parsed.password is not None
            or parsed.query or parsed.fragment or any(ch.isspace() for ch in address)
            or (parsed.scheme != "https" and not (parsed.scheme == "http" and is_loopback))):
        raise ConfigurationError("接入地址须使用 HTTPS，环回地址可使用 HTTP")
    path = re.fullmatch(r"/api/v1/public/runtime-connections/([0-9a-f-]{36})/check-in", parsed.path)
    if not path or str(UUID(path[1])) != path[1]:
        raise ConfigurationError("请从 Summer 复制含运行时 UUID 的完整接入地址")
    return address


def require_private(path, mode, kind):
    info = path.lstat()
    if info.st_uid != os.getuid() or not kind(info.st_mode) or stat.S_IMODE(info.st_mode) != mode:
        raise ConfigurationError("配置目录须为当前用户的 0700 普通目录，配置文件权限须为 0600")


def read_settings(path):
    require_private(path.parent, 0o700, stat.S_ISDIR)
    require_private(path, 0o600, stat.S_ISREG)
    return json.loads(path.read_text(encoding="utf-8"))


def read_environments(registry):
    path = registry.expanduser().absolute()
    if not path.exists():
        raise ConfigurationError("找不到环境登记文件，请使用 --registry 指定文件，或用 --config 直接指定配置")
    info = path.lstat()
    if info.st_uid != os.getuid() or not stat.S_ISREG(info.st_mode) or stat.S_IMODE(info.st_mode) != 0o600:
        raise ConfigurationError("环境登记文件须为当前用户的 0600 普通文件")
    data = json.loads(path.read_text(encoding="utf-8"))
    environments = {}
    directories = set()
    addresses = set()
    for name, environment in data["environments"].items():
        if not re.fullmatch(r"[a-z][a-z0-9_-]*", name):
            raise ConfigurationError("环境名称须以小写字母开头，可包含小写字母、数字、连字符和下划线")
        address = check_address(environment["url"])
        config = path.parent / Path(environment["config"]).expanduser()
        directory = config.parent.resolve()
        if directory in directories or address in addresses:
            raise ConfigurationError("各环境须使用独立的运行时接入地址和私有配置目录")
        directories.add(directory)
        addresses.add(address)
        environments[name] = (address, config)
    default = data["default"]
    if default not in environments:
        raise ConfigurationError("默认环境须已登记")
    return default, environments


def read_workspace(value):
    workspace = Path(value).expanduser()
    if not workspace.is_absolute() or not workspace.is_dir():
        raise ConfigurationError("工作目录须为已存在的绝对路径")
    return str(workspace.resolve(strict=True))


def validate_token(token):
    if not re.fullmatch(r"[A-Za-z0-9_-]{43}", token):
        raise ConfigurationError("凭据格式不符，请使用 Summer 生成的接入凭据")
    return token


def configure(path, address, workspace, replace):
    address = check_address(address)
    existing = read_settings(path) if replace else {}
    if replace and existing.get("url") != address:
        raise ConfigurationError("轮换地址与原配置不一致，请检查运行时 ID 和目标地址")
    if not replace and os.path.lexists(path):
        raise ConfigurationError("配置已存在，轮换同一连接时使用 --replace")
    workspace = workspace or existing.get("defaultFilePath")
    folder = read_workspace(workspace) if workspace else None
    if not os.isatty(0):
        raise ConfigurationError("请在本机交互式终端隐式输入凭据")
    with warnings.catch_warnings():
        warnings.simplefilter("error", getpass.GetPassWarning)
        token = validate_token(getpass.getpass("Summer 接入凭据（隐式输入）: ").strip())
    path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    require_private(path.parent, 0o700, stat.S_ISDIR)
    settings = {"url": address, "token": token, "interval": existing.get("interval", DEFAULT_INTERVAL)}
    if folder:
        settings["defaultFilePath"] = folder
    with NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent, delete=False) as output:
        staged = Path(output.name)
        try:
            json.dump(settings, output, indent=2, ensure_ascii=False)
            output.write("\n")
            output.flush()
            os.fsync(output.fileno())
            if replace:
                os.replace(staged, path)
            else:
                os.link(staged, path)
        finally:
            staged.unlink(missing_ok=True)
    print("配置已保存，凭据存放在私有配置文件。")


def read_frames(process, frames):
    try:
        for line in process.stdout:
            frame = json.loads(line)
            if not isinstance(frame, dict):
                break
            frames.put(frame)
    except (ValueError, OSError):
        pass
    finally:
        frames.put(None)


def rpc(process, frames, request):
    process.stdin.write(json.dumps(request) + "\n")
    process.stdin.flush()
    if "id" not in request:
        return
    deadline = time.monotonic() + TIMEOUT
    while time.monotonic() < deadline:
        frame = frames.get(timeout=max(0, deadline - time.monotonic()))
        if frame is None:
            break
        if frame.get("id") == request["id"]:
            if "result" in frame and "error" not in frame:
                return
            break
    raise ConnectionError


@contextmanager
def open_probe(executable, directory, workspace):
    home = directory / "app-server-home"
    home.mkdir(mode=0o700, exist_ok=True)
    require_private(home, 0o700, stat.S_ISDIR)
    with subprocess.Popen(
        [executable, "app-server", "--listen", "stdio://"],
        cwd=workspace or home,
        env={"PATH": os.environ.get("PATH", os.defpath), "HOME": str(home), "CODEX_HOME": str(home)},
        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
        text=True, encoding="utf-8",
    ) as process:
        frames = Queue()
        Thread(target=read_frames, args=(process, frames), daemon=True).start()
        try:
            rpc(process, frames, {"id": 1, "method": "initialize", "params": {
                "clientInfo": {"name": "summer-local-check-in", "version": "1.0.0"}
            }})
            rpc(process, frames, {"method": "initialized"})
            yield process, frames
        finally:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=4)
                except subprocess.TimeoutExpired:
                    process.kill()


def post_check_in(url, token, workspace, opener):
    headers = {"Authorization": "Bearer " + token}
    body = b""
    if workspace:
        body = json.dumps({"localDirectory": workspace}).encode("utf-8")
        headers["Content-Type"] = "application/json"
    request = Request(url, method="POST", data=body, headers=headers)
    try:
        with opener.open(request, timeout=TIMEOUT) as response:
            return response.status
    except HTTPError as error:
        error.close()
        return error.code


def report(path, executable, watch, expected_address=None, execute_roots=(), codex_home=None, ca_file=None, sse=False, after_turn=None):
    if not os.path.lexists(path):
        raise ConfigurationError("尚未录入该运行时的接入凭据，请先执行 configure")
    settings = read_settings(path)
    url = check_address(settings["url"])
    if expected_address is not None and url != expected_address:
        raise ConfigurationError("私有配置的接入地址与所选环境不一致")
    token = validate_token(settings["token"])
    folder = settings.get("defaultFilePath")
    workspace = read_workspace(folder) if folder else None
    interval = settings.get("interval", DEFAULT_INTERVAL)
    if type(interval) is not int or interval < 1:
        raise ConfigurationError("报到间隔须为正整数秒")
    if not executable or not Path(executable).is_file() or not Path(executable).is_absolute() or not os.access(executable, os.X_OK):
        raise ConfigurationError("请安装 Codex CLI 或使用 --codex 指定可执行文件的绝对路径")
    if execute_roots and (not watch or not url.startswith("https://")):
        raise ConfigurationError("持续执行通道须使用 HTTPS 和 --watch")
    context = ssl.create_default_context(cafile=ca_file) if ca_file else ssl.create_default_context()
    opener = build_opener(ProxyHandler({}), NoRedirect(), HTTPSHandler(context=context))
    roots = [Path(read_workspace(root)) for root in execute_roots]
    if any(len(root.parts) < 3 or root == Path.home() or root.is_relative_to(Path.home() / ".codex") for root in roots):
        raise ConfigurationError("请提供具体的获准工作区，不能授权整个用户目录或 Codex 数据目录")
    if roots:
        home = Path(read_workspace(codex_home or Path.home() / ".codex"))
        if any(home.is_relative_to(root) or root.is_relative_to(home) for root in roots):
            raise ConfigurationError("工作区不能包含 Codex 数据目录")
    lock = os.open(path.parent / ".reporter.lock", os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    with os.fdopen(lock, "r+") as handle:
        try:
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise ConfigurationError("该配置已有报到进程运行") from None
        stop = Event()
        worker = None
        if roots:
            from execute import TurnUpload, run_execution, run_legacy_execution
            trigger = TurnUpload(after_turn, roots) if after_turn else None
            worker = Thread(target=run_execution if sse else run_legacy_execution,
                            args=(url, token, executable, home, roots, opener, stop, trigger), daemon=True)
            worker.start()
        try:
            return report_loop(path, executable, watch, url, token, workspace, interval, opener)
        finally:
            stop.set()
            if worker:
                worker.join(timeout=10)


def report_loop(path, executable, watch, url, token, workspace, interval, opener):
    with open_probe(executable, path.parent, workspace) as (process, frames):
        number = 2
        failures = 0
        while True:
            rpc(process, frames, {"id": number, "method": "config/read", "params": {
                "includeLayers": False
            }})
            print("Codex App Server stdio 已验证", flush=True)
            try:
                status = post_check_in(url, token, workspace, opener)
            except (URLError, TimeoutError):
                print("Summer 报到连接失败，请核对网络与 TLS 信任。", flush=True)
                status = None
            else:
                print(f"Summer 报到 HTTP {status}", flush=True)
            if not watch or status is not None and status < 500 and status != 204:
                return 0 if status == 204 else 1
            failures = 0 if status == 204 else failures + 1
            if failures == 3:
                return 1
            number += 1
            time.sleep(min(interval, 5) if failures else interval)


def stop_reporter(_signum, _frame):
    raise KeyboardInterrupt


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    target = parser.add_mutually_exclusive_group()
    target.add_argument("--env", help="选择已登记的环境，省略时使用默认环境")
    target.add_argument("--config", type=Path, help="直接指定单个私有配置文件")
    parser.add_argument("--registry", type=Path, default=DEFAULT_REGISTRY, help="环境登记文件")
    modes = parser.add_subparsers(dest="mode", required=True)
    modes.add_parser("list", help="列出已登记环境及配置状态")
    setup = modes.add_parser("configure")
    setup.add_argument("address", nargs="?")
    setup.add_argument("--workspace")
    setup.add_argument("--replace", action="store_true")
    sender = modes.add_parser("report")
    sender.add_argument("--codex", default=shutil.which("codex"))
    sender.add_argument("--watch", action="store_true")
    sender.add_argument("--execute-root", action="append", default=[], help="启用出站执行通道，并限定获准的本机目录")
    sender.add_argument("--codex-home", help="执行所用的本机 Codex 数据目录")
    sender.add_argument("--ca-file", type=Path, help="接入 HTTPS 私有 CA 时指定 PEM 证书文件")
    sender.add_argument("--sse", action="store_true", help="使用 SSE 下发和批量事件回传")
    sender.add_argument("--upload-after-turn", nargs=2, metavar=("CLIENT", "CONFIG"))
    args = parser.parse_args()
    if args.mode == "report" and args.upload_after_turn and not args.execute_root:
        parser.error("--upload-after-turn requires --execute-root")
    signal.signal(signal.SIGTERM, stop_reporter)
    try:
        address = None
        if args.config is not None:
            if args.mode == "list":
                parser.error("list 使用环境登记文件")
            path = args.config.expanduser().absolute()
        else:
            default, environments = read_environments(args.registry)
            name = args.env if args.env is not None else default
            if name not in environments:
                raise ConfigurationError("环境未登记，请运行 list 查看可用环境")
            if args.mode == "list":
                for env, (_, config) in environments.items():
                    label = "（默认）" if env == default else ""
                    status = "已有私有配置" if config.is_file() else "待录入凭据"
                    print(f"{env}{label}  {status}")
                return 0
            address, path = environments[name]
        if args.mode == "configure":
            if address is None and args.address is None:
                parser.error("--config 模式下 configure 需要接入地址")
            if address is not None and args.address is not None and args.address != address:
                raise ConfigurationError("输入的接入地址与所选环境不一致")
            configure(path, address or args.address, args.workspace, args.replace)
            return 0
        return report(path, args.codex, args.watch, expected_address=address,
                      execute_roots=args.execute_root, codex_home=args.codex_home, ca_file=args.ca_file, sse=args.sse, after_turn=args.upload_after_turn)
    except KeyboardInterrupt:
        return 130
    except ConfigurationError as error:
        print(error, flush=True)
        return 1
    except (ConnectionError, Empty):
        print("本机 Codex App Server stdio 探测失败，未发送本次报到。", flush=True)
        return 1
    except getpass.GetPassWarning:
        print("终端无法隐藏输入，请改用本机交互式终端。", flush=True)
        return 1
    except (ValueError, OSError, KeyError, TypeError, AttributeError, EOFError):
        print("操作未完成，请检查接入地址、私有配置、Codex 路径及进程状态。", flush=True)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
