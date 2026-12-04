#!/usr/bin/env python3
"""Run one Summer-managed rathole server or client."""
import argparse
import errno
import hashlib
import hmac
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import logging
import os
from pathlib import Path
import re
import signal
import socket
import ssl
import subprocess
import sys
import tempfile
import time
import unicodedata
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

POLL_SECONDS = 5
LEASE_SECONDS = 60
REPORT_SECONDS = 30
LOGGER = logging.getLogger("rathole-agent")


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, msg, headers, newurl):
        return None


def stop(process):
    if process is not None and process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


class RetryLog:
    def __init__(self, operation):
        self.operation = operation
        self.cause = None
        self.reported_at = 0.0
        self.failures = 0
        self.suppressed = 0

    def failed(self, cause):
        now = time.monotonic()
        self.failures += 1
        if cause != self.cause or now - self.reported_at >= REPORT_SECONDS:
            LOGGER.warning("%s失败：%s。%d 秒后重试（连续失败 %d 次，省略重复 %d 条）。",
                           self.operation, cause, POLL_SECONDS, self.failures, self.suppressed)
            self.cause = cause
            self.reported_at = now
            self.suppressed = 0
        else:
            self.suppressed += 1

    def recovered(self):
        if self.failures:
            LOGGER.info("%s恢复（此前连续失败 %d 次）。", self.operation, self.failures)
        self.cause = None
        self.failures = 0
        self.suppressed = 0


def network_cause(error):
    cause = error.reason if isinstance(error, URLError) else error
    if isinstance(cause, ssl.SSLCertVerificationError):
        return "TLS 证书校验失败，请核对 Summer 域名与证书信任链"
    if isinstance(cause, ssl.SSLError):
        return "TLS 握手失败，请核对 Summer HTTPS 入口"
    if isinstance(cause, socket.gaierror):
        return "域名无法解析，请核对 Summer 地址和 DNS"
    if isinstance(cause, TimeoutError):
        return "连接或读取超时，请检查 Summer 服务状态"
    code = getattr(cause, "errno", None)
    return {
        errno.ECONNREFUSED: "连接被拒绝，请检查 Summer 是否监听该端口",
        errno.ECONNRESET: "连接被对端重置，请检查 Summer 服务或反向代理",
        errno.ENETUNREACH: "网络不可达，请检查到 Summer 的路由",
        errno.EHOSTUNREACH: "主机不可达，请检查到 Summer 的路由",
    }.get(code, "网络请求失败（{}{}）".format(
        type(cause).__name__, ", errno=" + str(code) if isinstance(code, int) else ""))


def read_config(response, mode):
    payload = json.load(response)
    agent = payload.get("data") if isinstance(payload, dict) and payload.get("success") is True else None
    return validate_config(agent, mode)


def validate_config(agent, mode):
    if not isinstance(agent, dict) or agent.get("mode") != mode:
        raise ValueError("unexpected response")
    state = agent["state"]
    if state not in ("READY", "PENDING", "DISABLED", "WAITING", "REJECTED", "REVOKED"):
        raise ValueError("unknown state")
    if state == "READY" and (not isinstance(agent.get("toml"), str) or not agent["toml"]):
        raise ValueError("missing config")
    if state == "PENDING":
        if not isinstance(agent.get("pairingCode"), str) or not re.fullmatch(r"[0-9]{8}", agent["pairingCode"]):
            raise ValueError("invalid pairing code")
        if not isinstance(agent.get("expiresAt"), str) or not re.fullmatch(r"[0-9T:Z.+-]+", agent["expiresAt"]):
            raise ValueError("invalid pairing expiration")
    return agent


def run(args, token, mode, config):
    process = None
    last_config = None
    last_success = 0.0
    last_notice = None
    handlers = [NoRedirect()]
    if urlsplit(args.summer).scheme == "http":
        handlers.append(ProxyHandler({}))
    opener = build_opener(*handlers)
    endpoint = args.summer.rstrip("/") + "/rathole-agent/v1/config"
    request = Request(endpoint, method="POST",
                      headers={"Authorization": "Bearer " + token, "Accept": "application/json"})
    control = RetryLog("拉取 Summer 配置")
    process_log = RetryLog("运行 rathole")
    LOGGER.info("部署代理已启动 mode=%s summer=%s", mode, endpoint)

    def notice(message):
        nonlocal last_notice
        if message != last_notice:
            LOGGER.info("%s", message)
            last_notice = message

    try:
        while True:
            if process is not None and (status := process.poll()) is not None:
                process_log.failed("进程退出（状态码 {}）".format(status))
                process = None
            try:
                with opener.open(request, timeout=8) as response:
                    agent = read_config(response, mode)
            except HTTPError as error:
                if error.code in (401, 403):
                    LOGGER.error("Summer 拒绝部署认证（HTTP %d）。请更新部署令牌后重启代理。", error.code)
                    raise SystemExit(1) from None
                hint = "，请检查反向代理是否转发配置接口" if error.code == 404 else ""
                control.failed("Summer 返回 HTTP {}{}".format(error.code, hint))
            except (URLError, OSError) as error:
                control.failed(network_cause(error))
            except (ValueError, KeyError):
                control.failed("Summer 响应格式或运行模式不匹配")
            else:
                control.recovered()
                last_success = time.monotonic()
                try:
                    state = agent["state"]
                    if state == "READY":
                        next_config = agent["toml"]
                        if next_config != last_config or process is None:
                            stop(process)
                            process = None
                            with open(config, "w", encoding="utf-8", opener=private_file) as target:
                                target.write(next_config)
                            process = subprocess.Popen([args.rathole, "--" + mode, str(config)])
                            if last_config != next_config:
                                LOGGER.info("配置已下发，已启动 rathole mode=%s", mode)
                            last_config = next_config
                        else:
                            process_log.recovered()
                        last_notice = None
                    else:
                        stop(process)
                        process = None
                        last_config = None
                        config.unlink(missing_ok=True)
                        if state == "PENDING":
                            notice("等待审核。配对码 {}，有效期至 {}。".format(
                                agent["pairingCode"], agent["expiresAt"]))
                        else:
                            notice("连接状态 " + state)
                except OSError as error:
                    code = errno.errorcode.get(error.errno, "UNKNOWN")
                    process_log.failed("启动或应用配置失败（{}）".format(code))

            if process is not None and time.monotonic() - last_success >= LEASE_SECONDS:
                stop(process)
                process = None
                config.unlink(missing_ok=True)
                LOGGER.warning("连续 %d 秒未取得有效配置，rathole 已停止。", LEASE_SECONDS)
            time.sleep(POLL_SECONDS)
    finally:
        stop(process)


class PushRuntime:
    def __init__(self, rathole, mode, config):
        self.rathole = rathole
        self.mode = mode
        self.config = config
        self.process = None
        self.revision = 0
        self.last_config = None
        self.last_accepted = None
        self.desired = None
        self.failures = RetryLog("运行 rathole")

    def apply(self, revision, desired):
        toml = desired.get("toml") if desired["state"] == "READY" else None
        if toml != self.last_config or (toml and self.process is None):
            self.stop()
            if toml:
                with open(self.config, "w", encoding="utf-8", opener=private_file) as target:
                    target.write(toml)
                self.process = subprocess.Popen([self.rathole, "--" + self.mode, str(self.config)])
        if desired != self.desired:
            state = desired["state"]
            if state == "PENDING":
                LOGGER.info("等待审核。配对码 %s，有效期至 %s。", desired["pairingCode"], desired["expiresAt"])
            else:
                LOGGER.info("Summer 已下发配置 mode=%s state=%s revision=%d", self.mode, state, revision)
        self.last_config = toml
        self.last_accepted = time.monotonic()
        self.revision = revision
        self.desired = desired

    def stop(self):
        stop(self.process)
        self.process = None
        self.config.unlink(missing_ok=True)

    def tick(self):
        if self.process is not None and (status := self.process.poll()) is not None:
            self.failures.failed("进程退出（状态码 {}）".format(status))
            self.stop()
        if self.last_accepted is not None and time.monotonic() - self.last_accepted >= LEASE_SECONDS:
            self.stop()
            self.last_accepted = None
            LOGGER.warning("连续 %d 秒未收到 Summer 配置，rathole 已停止。", LEASE_SECONDS)


def serve_management(args, token, mode, config):
    host, sep, port = args.manage_listen.rpartition(":")
    if not sep or not host or not port.isdecimal() or not 1 <= int(port) <= 65535:
        raise ValueError("管理接口监听地址须为 IPv4:端口")
    runtime = PushRuntime(args.rathole, mode, config)
    credential = ("Bearer " + token).encode("ascii")

    class ConfigHandler(BaseHTTPRequestHandler):
        def setup(self):
            self.request.settimeout(3)
            super().setup()

        def log_message(self, *_args):
            pass

        def response(self, status):
            self.send_response(status)
            self.send_header("Content-Length", "0")
            self.send_header("Cache-Control", "no-store")
            self.end_headers()

        def do_PUT(self):
            if self.path != "/v1/config":
                return self.response(404)
            authorization = self.headers.get("Authorization", "").encode("utf-8")
            if not hmac.compare_digest(authorization, credential):
                return self.response(401)
            if self.headers.get_content_type() != "application/json":
                return self.response(415)
            try:
                size = int(self.headers.get("Content-Length", "0"))
                if not 1 <= size <= 2 * 1024 * 1024:
                    return self.response(413)
                desired = json.loads(self.rfile.read(size))
                validate_config(desired, mode)
                revision = desired.pop("revision")
                if type(revision) is not int or revision < 1:
                    raise ValueError("invalid revision")
            except (ValueError, KeyError, TimeoutError):
                return self.response(400)
            if revision < runtime.revision or (revision == runtime.revision and runtime.desired != desired):
                return self.response(409)
            try:
                runtime.apply(revision, desired)
                if runtime.process is not None:
                    runtime.failures.recovered()
            except OSError as failure:
                runtime.failures.failed("应用配置失败（{}）".format(errno.errorcode.get(failure.errno, "UNKNOWN")))
                return self.response(503)
            self.response(204)

    try:
        with HTTPServer((host, int(port)), ConfigHandler) as server:
            server.timeout = 1
            LOGGER.info("rathole 管理接口已监听 mode=%s address=%s", mode, args.manage_listen)
            while True:
                runtime.tick()
                server.handle_request()
    finally:
        runtime.stop()


def private_file(path, flags):
    return os.open(path, flags, 0o600)


def main():
    logging.Formatter.converter = time.gmtime
    logging.basicConfig(level=logging.INFO, stream=sys.stdout,
                        format="%(asctime)sZ %(levelname)s rathole-agent: %(message)s",
                        datefmt="%Y-%m-%dT%H:%M:%S")
    parser = argparse.ArgumentParser(description=__doc__)
    operation = parser.add_mutually_exclusive_group(required=True)
    operation.add_argument("--manage-listen", help="Listen for Summer configuration PUT requests, e.g. 0.0.0.0:8233")
    operation.add_argument("--summer", help="Legacy Summer configuration polling origin (HTTPS)")
    parser.add_argument("--allow-docker-host-http", action="store_true",
                        help="Allow HTTP to host.docker.internal for local Docker development")
    parser.add_argument("--mode", choices=("server", "client"), help="Role when using RATHOLE_MANAGEMENT_PASSWORD")
    parser.add_argument("--token-file", type=Path, help="Legacy deployment token file")
    parser.add_argument("--rathole", default="rathole")
    args = parser.parse_args()
    if args.summer:
        url = urlsplit(args.summer)
        local = url.hostname in ("localhost", "127.0.0.1", "::1")
        docker_host = args.allow_docker_host_http and url.hostname == "host.docker.internal"
        if (url.scheme != "https" and not (url.scheme == "http" and (local or docker_host))
                or not url.hostname or url.username is not None or url.path not in ("", "/")
                or url.query or url.fragment):
            parser.error("--summer must be an HTTPS origin, loopback HTTP, or explicitly enabled Docker host HTTP")
    password = os.environ.pop("RATHOLE_MANAGEMENT_PASSWORD", None)
    if password is not None:
        if args.token_file is not None or not args.manage_listen or not args.mode:
            parser.error("RATHOLE_MANAGEMENT_PASSWORD requires --manage-listen and --mode, without --token-file")
        if (not password.strip(" ") or any(unicodedata.category(char) in ("Cc", "Cs") for char in password)
                or not 12 <= len(password.encode("utf-16-le")) // 2 <= 200):
            parser.error("RATHOLE_MANAGEMENT_PASSWORD must be non-blank and 12–200 characters without controls")
        mode = args.mode
        material = ("summer-rathole-management-password:" + mode + ":" + password).encode("utf-8")
        token = mode[0] + "_" + hashlib.sha256(material).hexdigest()
    else:
        if args.token_file is None or args.mode is not None:
            parser.error("provide --token-file or set RATHOLE_MANAGEMENT_PASSWORD and --mode")
        if args.token_file.stat().st_mode & 0o077:
            parser.error("--token-file must be private (chmod 600)")
        token = args.token_file.read_text(encoding="ascii").strip()
        if not re.fullmatch(r"[sc]_[0-9a-f]{64}", token):
            parser.error("invalid deployment token")
        mode = "server" if token.startswith("s_") else "client"

    def interrupt(_signum, _frame):
        raise KeyboardInterrupt

    signal.signal(signal.SIGTERM, interrupt)
    try:
        with tempfile.TemporaryDirectory(prefix="summer-rathole-") as directory:
            config = Path(directory) / "rathole.toml"
            if args.manage_listen:
                serve_management(args, token, mode, config)
            else:
                run(args, token, mode, config)
    except KeyboardInterrupt:
        pass
    except (ValueError, OSError) as failure:
        LOGGER.error("部署代理启动失败（%s）", errno.errorcode.get(getattr(failure, "errno", None), type(failure).__name__))
        raise SystemExit(1) from None


if __name__ == "__main__":
    main()
