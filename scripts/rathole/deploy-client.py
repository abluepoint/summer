#!/usr/bin/env python3
"""Register and run a Summer-managed rathole client from a terminal."""
import argparse
from getpass import getpass
import ipaddress
import json
import os
import re
import subprocess
import sys
import time
import unicodedata
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener
from uuid import UUID

IMAGE = "abluepoint/rathole-summer:v1.1.0-client-0.6.10"
MANAGEMENT_PORT = 8234
PASSWORD_KEY = "RATHOLE_MANAGEMENT_PASSWORD"
TOKEN_KEY = "SUMMER_ACCESS_TOKEN"


class DeploymentError(Exception):
    pass


class ApiError(DeploymentError):
    def __init__(self, method, path, status):
        self.status = status
        hint = {401: "，请检查 Summer 访问令牌", 403: "，请检查客户端查看及配置权限"}.get(status, "")
        super().__init__(f"Summer {method} {path} 返回 HTTP {status}{hint}")


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def port_number(value):
    number = int(value)
    if not 1 <= number <= 65535:
        raise argparse.ArgumentTypeError("端口须为 1–65535")
    return number


def origin(value):
    try:
        url = urlsplit(value)
        if (any(char.isspace() for char in value) or url.path not in ("", "/") or not url.hostname
                or url.username is not None or url.query or url.fragment or any(c in value for c in "?#")
                or url.netloc.endswith(":")):
            raise ValueError
        host = url.hostname
        if ":" in host:
            host = f"[{ipaddress.IPv6Address(host)}]"
        local = host in ("127.0.0.1", "[::1]")
        if url.scheme != "https" and not (url.scheme == "http" and local):
            raise ValueError
        if url.port == 0:
            raise ValueError
        default = 443 if url.scheme == "https" else 80
        port = "" if url.port in (None, default) else f":{url.port}"
        return f"{url.scheme}://{host}{port}"
    except ValueError:
        raise argparse.ArgumentTypeError("填写 HTTPS 源地址，本机环回可用 HTTP，地址只含主机和可选端口") from None


def remote_endpoint(value):
    try:
        url = urlsplit(value)
        if (url.scheme != "wss" or not url.hostname or url.username is not None or url.port == 0
                or any(char.isspace() or char in "?#" for char in value)):
            raise ValueError
        return value
    except ValueError:
        raise argparse.ArgumentTypeError("远端服务端须填写完整的 wss:// 连接地址") from None


def target_address(value):
    try:
        addr = urlsplit("http://" + value)
        if not (re.fullmatch(r"[A-Za-z0-9.\[\]:-]+", value) and addr.hostname and 1 <= (addr.port or 0) <= 65535):
            raise ValueError
        return value
    except ValueError:
        raise argparse.ArgumentTypeError("转发目标须为主机名或 IP，并带有效端口") from None


def secret(key, label):
    value = os.environ.get(key)
    if value is None and sys.stdin.isatty():
        value = getpass(label + " ")
    if not value:
        raise DeploymentError(f"请设置环境变量 {key}")
    return value


def summer_api(base, token):
    opener = build_opener(NoRedirect())

    def call(path, method="GET", data=None):
        req = Request(base + "/api/v1/platform/rathole-connections" + path,
                      data=None if data is None else json.dumps(data).encode("utf-8"),
                      headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"},
                      method=method)
        try:
            with opener.open(req, timeout=10) as reply:
                result = json.load(reply)
                if isinstance(result, dict) and "data" in result:
                    success = result["code"] == 10000 if "code" in result else result.get("success") is True
                    if success:
                        return result["data"]
        except HTTPError as error:
            raise ApiError(method, path, error.code) from None
        except (URLError, TimeoutError, OSError):
            raise DeploymentError(f"Summer {method} {path} 连接失败。可核对地址、证书后用原参数重试。") from None
        except ValueError:
            pass
        raise DeploymentError(f"Summer {method} {path} 返回了非预期响应")

    return call


def docker(*args, password=None):
    env = dict(os.environ)
    env.pop(TOKEN_KEY, None)
    env.pop(PASSWORD_KEY, None)
    if password is not None:
        env[PASSWORD_KEY] = password
    try:
        result = subprocess.run(["docker", *args], capture_output=True, text=True, check=False, env=env, timeout=25)
    except FileNotFoundError:
        raise DeploymentError("请先安装 Docker CLI") from None
    except subprocess.TimeoutExpired:
        raise DeploymentError(f"docker {' '.join(args[:2])} 超时，可用原参数重试") from None
    if result.returncode:
        if args[:2] == ("image", "inspect"):
            raise DeploymentError(f"无法使用本机镜像 {IMAGE}，请检查 Docker 并先导入当前统一客户端镜像")
        raise DeploymentError(f"docker {' '.join(args[:2])} 失败，请检查 Docker、容器名和管理端口")
    return result.stdout + result.stderr if args[0] == "logs" else result.stdout


def find_container(name):
    names = docker("container", "ls", "--all", "--format", "{{.Names}}").splitlines()
    return json.loads(docker("container", "inspect", name))[0] if name in names else None


def current_client(api, client_id):
    client = next((row for row in api("/clients") if row["id"] == client_id), None)
    if not client:
        raise DeploymentError("Summer 找不到这条客户端记录")
    return client


def request_pairing(client, api, opts):
    values = {"remoteUrl": opts.remote_url} if opts.remote_url else {"serverId": opts.server_id}
    for attempt in range(2):
        if client.get("remoteUrl") or client.get("serverId"):
            if (not all(client.get(key) == value for key, value in values.items())
                    or (client.get("purpose") and client["purpose"] != opts.purpose)):
                raise DeploymentError("此客户端已有不同的配对，请在本机 Summer 核对后重试")
            if not client.get("pairEnabled") or client["state"] in ("DISABLED", "REJECTED", "REVOKED", "EXPIRED", "DELETED"):
                raise DeploymentError("现有配对已停止，请在 Summer 处理后重试")
            return
        try:
            api(f"/clients/{client['id']}/pairing", "POST", {
                **values, "name": opts.name, "purpose": opts.purpose, "version": client["version"],
            })
            return
        except ApiError as error:
            if error.status != 409 or attempt:
                raise
            client = current_client(api, client["id"])


def configure_forwarding(client_id, api, opts):
    for attempt in range(2):
        rule = next((row for row in api("/clients/forwards")
                     if row["ownerId"] == client_id and row["name"] == opts.rule_name), None)
        if rule:
            if rule["address"] != opts.local_address or rule["protocol"] != opts.protocol:
                raise DeploymentError("已有同名转发规则使用不同目标或协议，请先在 Summer 核对")
            return
        try:
            api(f"/clients/{client_id}/forwards", "POST", {
                "name": opts.rule_name, "address": opts.local_address, "protocol": opts.protocol,
            })
            return
        except ApiError as error:
            if error.status != 409 or attempt:
                raise


def wait_for_pairing(api, client_id, opts):
    print(f"客户端 {opts.name} 已启动，正在提交配对申请。", flush=True)
    deadline = time.monotonic() + opts.timeout
    while True:
        client = current_client(api, client_id)
        state = client["state"]
        if state in ("APPROVED", "PENDING") and client.get("lastPollAt") and not client.get("deliveryError"):
            print("服务端已批准配对。" if state == "APPROVED" else
                  "配对申请已送达。请服务端管理员在 Summer 的「配对管理」中批准。")
            print(f"服务端需配置同名转发规则 {opts.rule_name}（{opts.protocol.upper()}）。")
            return
        if state in ("REJECTED", "REVOKED", "EXPIRED", "DISABLED", "DELETED"):
            raise DeploymentError(f"配对状态为 {state}，请在 Summer 核对")
        if time.monotonic() >= deadline:
            error = client.get("deliveryError") or "无"
            hint = ("请核对 Summer 保存的密码和容器启动密码" if error == "HTTP_401"
                    else "请检查管理地址、HTTPS 反代和容器日志，再用原参数重试")
            raise DeploymentError(f"等待提交配对申请超时，状态 {state}，下发错误 {error}。{hint}。")
        time.sleep(min(2, max(0, deadline - time.monotonic())))


def deploy(opts, api, password):
    docker("image", "inspect", IMAGE)
    existing = find_container(opts.name)
    if opts.server_id:
        options = api("/clients/server-options")
        if not any(row["id"] == opts.server_id and row["enabled"] for row in options):
            raise DeploymentError("指定的服务端未启用、没有转发配置，或不在可选列表中")

    def registered():
        return next((row for row in api("/clients") if row.get("managementUrl") == opts.management_url), None)

    client = registered()
    if existing and (not client or (existing["Config"].get("Labels") or {}).get("com.abluepoint.rathole.client-id") != client["id"]):
        raise DeploymentError("该容器名已占用，请选择其他名称")

    if not client:
        try:
            created = api("/clients/management", "POST", {
                "name": opts.name, "managementUrl": opts.management_url, "password": password,
            })
            client = current_client(api, created["id"])
        except ApiError as error:
            if error.status != 409 or (client := registered()) is None:
                raise

    if client["name"] != opts.name:
        raise DeploymentError("管理地址已被其他客户端使用，请核对名称和地址")
    client_id = client["id"]
    publish = f"127.0.0.1:{opts.management_port}:{MANAGEMENT_PORT}"
    runtime_options = ["--network", opts.network] if opts.network else []
    if urlsplit("http://" + opts.local_address).hostname == "host.docker.internal":
        runtime_options += ["--add-host", "host.docker.internal:host-gateway"]
    request_identity = json.dumps([opts.summer_url, IMAGE, publish, runtime_options], separators=(",", ":"))
    labels = {
        "com.abluepoint.rathole.client-id": client_id,
        "com.abluepoint.rathole.launch": request_identity,
    }
    if existing:
        config = existing["Config"]
        if any((config.get("Labels") or {}).get(key) != value for key, value in labels.items()):
            raise DeploymentError("已有容器的启动参数与本次部署不一致，请先核对容器")
        if PASSWORD_KEY + "=" + password not in config.get("Env", []):
            raise DeploymentError("输入的管理密码和已有容器配置不一致")
    configure_forwarding(client_id, api, opts)
    request_pairing(client, api, opts)
    if not existing:
        label_args = [arg for key, value in labels.items() for arg in ("--label", key + "=" + value)]
        docker("run", "-d", "--pull", "never", "--name", opts.name, "--restart", "unless-stopped",
               "--read-only", "--tmpfs", "/tmp:mode=1777", "-p", publish, *runtime_options,
               *label_args, "--env", PASSWORD_KEY, IMAGE, "--mode", "client",
               "--manage-listen", f"0.0.0.0:{MANAGEMENT_PORT}", password=password)
    elif not existing["State"]["Running"]:
        docker("start", opts.name)
    wait_for_pairing(api, client_id, opts)


def main():
    parser = argparse.ArgumentParser(description="登记并启动 rathole v1.1.0 客户端，向服务端提交配对申请")
    parser.add_argument("--summer-url", type=origin, required=True, help="Summer HTTPS 源地址，本机可用环回 HTTP")
    server = parser.add_mutually_exclusive_group(required=True)
    server.add_argument("--server-id", type=UUID, help="本机 Summer 的连接服务端 ID")
    server.add_argument("--remote-url", type=remote_endpoint, help="远端服务端的完整 wss:// 地址")
    parser.add_argument("--name", required=True, help="Summer 客户端名称及 Docker 容器名")
    parser.add_argument("--purpose", required=True, help="提交给服务端审核的客户端用途")
    parser.add_argument("--rule-name", default="default", help="与服务端一致的转发规则名称（默认 default）")
    parser.add_argument("--management-url", type=origin, required=True, help="Summer 可访问的客户端管理源地址")
    parser.add_argument("--local-address", type=target_address, required=True, help="客户端容器可访问的业务主机:端口")
    parser.add_argument("--protocol", choices=("tcp", "udp"), default="tcp")
    parser.add_argument("--management-port", type=port_number, default=MANAGEMENT_PORT, help="宿主机环回发布端口（默认 8234）")
    parser.add_argument("--network", help="Docker 网络名，同机服务端通常使用 rathole-dev_default")
    parser.add_argument("--timeout", type=int, default=75, help="等待申请提交的秒数（默认 75）")
    opts = parser.parse_args()
    opts.purpose = opts.purpose.strip()
    if not opts.purpose or len(opts.purpose.encode("utf-16-le")) // 2 > 500:
        parser.error("客户端用途须为 1–500 个字符")
    if not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,47}", opts.rule_name):
        parser.error("规则名称须为 1–48 个小写字母、数字、连字符或下划线，并以字母或数字开头")
    if opts.server_id:
        opts.server_id = str(opts.server_id)
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]{1,99}", opts.name) or opts.timeout < 1:
        parser.error("名称须为 2–100 个 Docker 名称字符，等待时长须大于 0")
    try:
        token = secret(TOKEN_KEY, "Summer API 访问令牌")
        password = secret(PASSWORD_KEY, "客户端管理密码")
        if (not password.strip(" ") or any(unicodedata.category(char) in ("Cc", "Cs") for char in password)
                or not 12 <= len(password.encode("utf-16-le")) // 2 <= 200):
            raise DeploymentError("管理密码须为 12–200 个字符且不含控制字符")
        deploy(opts, summer_api(opts.summer_url, token), password)
    except (DeploymentError, ValueError, KeyError, TypeError) as error:
        print(str(error) if isinstance(error, DeploymentError) else "读取 Summer 或 Docker 状态失败，请核对版本和响应格式",
              file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        print("\n已停止等待。可用原参数重试。", file=sys.stderr)
        return 130
    return 0


if __name__ == "__main__":
    sys.exit(main())
