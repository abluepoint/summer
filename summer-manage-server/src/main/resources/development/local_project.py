"""Descriptor-relative project operations on the device that owns the files."""

import base64
import codecs
import contextlib
import errno
import io
import json
import os
import stat
import sys
import uuid

MANIFEST = ".summer-project.json"
MAX_ADD = 8 * 1024 * 1024
MAX_READ = 64 * 1024
MAX_ENTRIES = 5000
DIRECTORY = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
READ_FILE = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK
TEXT_EXTENSIONS = {
    ".txt", ".md", ".java", ".kt", ".py", ".js", ".ts", ".tsx", ".jsx", ".json",
    ".yaml", ".yml", ".xml", ".html", ".css", ".csv", ".tsv", ".sql", ".properties",
    ".toml", ".go", ".rs", ".rb", ".sh", ".log",
}


class ProjectError(Exception):
    def __init__(self, code, message):
        super().__init__(message)
        self.code = code


def valid_name(name):
    if (not isinstance(name, str) or not name or name.startswith(".")
            or "/" in name or "\\" in name or any(ord(char) < 32 for char in name)):
        raise ProjectError("INVALID_REQUEST", "项目相对路径无效")
    return name


@contextlib.contextmanager
def descend(base_fd, parts):
    fd = os.dup(base_fd)
    try:
        for part in parts:
            child = os.open(part, DIRECTORY, dir_fd=fd)
            os.close(fd)
            fd = child
        yield fd
    finally:
        os.close(fd)


@contextlib.contextmanager
def project_root(path):
    if not isinstance(path, str) or not path.startswith("/"):
        raise ProjectError("REFUSED", "项目根目录不可访问")
    parts = [part for part in path.split("/") if part]
    candidate = "/" + "/".join(parts)
    home = os.path.expanduser("~")
    if (not parts or any(part in {".", ".."} for part in parts)
            or home == candidate or home.startswith(candidate + "/")):
        raise ProjectError("REFUSED", "项目根目录不可访问")
    root = os.open("/", DIRECTORY)
    try:
        with descend(root, parts) as directory:
            yield directory
    finally:
        os.close(root)


@contextlib.contextmanager
def regular_file(directory, name):
    file = os.open(name, READ_FILE, dir_fd=directory)
    try:
        attrs = os.fstat(file)
        if not stat.S_ISREG(attrs.st_mode):
            raise ProjectError("REFUSED", "只可读取项目内普通文件")
        with os.fdopen(file, "rb", closefd=False) as handle:
            yield handle, attrs
    finally:
        os.close(file)


def write_new(directory, name, content):
    temporary = ".summer-add-" + uuid.uuid4().hex
    file = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW,
                   mode=0o600, dir_fd=directory)
    try:
        with os.fdopen(file, "wb") as target:
            target.write(content)
            target.flush()
            os.fsync(target.fileno())
        # Atomic publish without overwriting, even when two callers add the same name.
        os.link(temporary, name, src_dir_fd=directory, dst_dir_fd=directory, follow_symlinks=False)
    finally:
        os.unlink(temporary, dir_fd=directory)


def metadata(name, attrs):
    return {"name": name, "directory": stat.S_ISDIR(attrs.st_mode),
            "size": attrs.st_size, "modified": attrs.st_mtime_ns // 1_000_000}


def entries(directory):
    visible = []
    with os.scandir(directory) as children:
        for entry in children:
            try:
                valid_name(entry.name)
                attrs = entry.stat(follow_symlinks=False)
            except (FileNotFoundError, ProjectError):
                continue
            if stat.S_ISDIR(attrs.st_mode) or stat.S_ISREG(attrs.st_mode):
                if len(visible) == MAX_ENTRIES:
                    raise ProjectError("INVALID_REQUEST", "此目录可见项目超过 5000 项")
                visible.append(metadata(entry.name, attrs))
    return sorted(visible, key=lambda entry: (not entry["directory"], entry["name"].casefold()))


def preview(directory, name):
    attrs = os.stat(name, dir_fd=directory, follow_symlinks=False)
    if not stat.S_ISREG(attrs.st_mode):
        raise ProjectError("REFUSED", "只可预览项目内普通文件")
    info = metadata(name, attrs)
    if os.path.splitext(name)[1].lower() not in TEXT_EXTENSIONS and name.lower() not in {"readme", "license", "makefile"}:
        return info
    with regular_file(directory, name) as (source, attrs):
        payload = source.read(MAX_READ + 1)
    truncated = len(payload) > MAX_READ
    try:
        text = codecs.getincrementaldecoder("utf-8-sig")().decode(payload[:MAX_READ], final=not truncated)
    except UnicodeError:
        return info
    if any((ord(char) < 32 or 127 <= ord(char) < 160) and char not in "\t\n\r" for char in text):
        return info
    return {**metadata(name, attrs), "text": text, "truncated": truncated}


def read_bytes(directory, name, args):
    offset, size = args["offset"], args["maxBytes"]
    if type(offset) is not int or offset < 0 or type(size) is not int or not 0 < size <= MAX_READ:
        raise ProjectError("INVALID_REQUEST", "读取窗口无效")
    with regular_file(directory, name) as (source, attrs):
        source.seek(offset, io.SEEK_SET)
        payload = source.read(size + 1)
    return {**metadata(name, attrs), "content": base64.b64encode(payload[:size]).decode("ascii"),
            "more": len(payload) > size}


def manifest(root, ref, args, creating):
    if creating:
        name = args.get("name")
        if not isinstance(name, str) or not 1 <= len(name.strip()) <= 100 or any(ord(char) < 32 for char in name):
            raise ProjectError("INVALID_REQUEST", "项目名称须为 1 至 100 个字符")
        value = {**ref, "name": name.strip()}
        content = json.dumps(value, ensure_ascii=False).encode("utf-8")
        if len(content) > 4096:
            raise ProjectError("INVALID_REQUEST", "项目记录过长")
        write_new(root, MANIFEST, content)
        return value
    with regular_file(root, MANIFEST) as (source, _):
        content = source.read(4097)
    if len(content) > 4096:
        raise ProjectError("REFUSED", "项目记录不可用")
    value = json.loads(content.decode("utf-8"))
    if (not isinstance(value, dict) or any(value.get(key) != expected for key, expected in ref.items())
            or not isinstance(value.get("name"), str) or not 1 <= len(value["name"]) <= 100):
        raise ProjectError("REFUSED", "工作目录未绑定至此项目")
    return value


def operate(request):
    operation, args = request["operation"], request["args"]
    parts = [valid_name(part) for part in request["path"]]
    ref = {key: request[key] for key in ("enterprise", "runtime", "project")}
    with project_root(request["root"]) as root:
        value = manifest(root, ref, args, operation == "create")
        if operation in {"create", "open"}:
            return {"name": value["name"]}
        if operation == "list":
            with descend(root, parts) as directory:
                return entries(directory)
        with descend(root, parts[:-1]) as directory:
            name = parts[-1]
            if operation == "preview":
                return preview(directory, name)
            if operation == "read":
                return read_bytes(directory, name, args)
            if operation == "add":
                content = base64.b64decode(args["content"], validate=True)
                if len(content) > MAX_ADD:
                    raise ProjectError("INVALID_REQUEST", "文件超过 8 MiB 添加上限")
                write_new(directory, name, content)
                return metadata(name, os.stat(name, dir_fd=directory, follow_symlinks=False))
    raise ProjectError("INVALID_REQUEST", "不支持此项目操作")


def response_for(request):
    try:
        return {"value": operate(request)}
    except ProjectError as exc:
        return {"error": exc.code, "message": str(exc)}
    except FileExistsError:
        return {"error": "CONFLICT", "message": "目标已有同名项目记录或文件，原内容已保留"}
    except FileNotFoundError:
        return {"error": "NOT_FOUND", "message": "项目或文件不存在"}
    except (NotADirectoryError, PermissionError):
        return {"error": "REFUSED", "message": "项目或路径不可访问"}
    except (ValueError, IndexError, KeyError, TypeError):
        return {"error": "INVALID_REQUEST", "message": "项目参数或记录无效"}
    except OSError as exc:
        if exc.errno == errno.ELOOP:
            return {"error": "REFUSED", "message": "项目文件操作拒绝符号链接"}
        return {"error": "IO_ERROR", "message": "本机文件操作失败"}


MAX_COMMAND = 12 * 1024 * 1024
MAX_RESULT = 8 * 1024 * 1024
FILES_HEADER = "X-Summer-Project-Files"
WORK_HEADER = "X-Summer-File-Request"
OPERATIONS = {"create", "open", "list", "add", "preview", "read"}


def execute_claim(body, runtime_id, grants):
    try:
        command = json.loads(body)
        if set(command) != {"operation", "enterprise", "runtime", "project", "actor", "path", "args"}:
            raise ValueError("invalid command")
        operation = command["operation"]
        if operation not in OPERATIONS or command["runtime"] != runtime_id:
            raise ValueError("unknown operation or runtime")
        if not isinstance(command["path"], list) or len(command["path"]) > 32 or not isinstance(command["args"], dict):
            raise ValueError("invalid path")
        if not isinstance(command["actor"], str):
            raise ValueError("invalid actor")
        grant = grants.get((command["enterprise"], command["project"]))
        actor = command["actor"]
        if grant is None or not (actor in grant["writers"] or operation not in {"create", "add"}
                                 and actor in grant["readers"]):
            return {"error": "ACCESS_DENIED"}
        return response_for({**command, "root": grant["root"]})
    except (ValueError, KeyError, TypeError):
        return {"error": "INVALID_REQUEST"}


def read_grants(settings):
    grants = {}
    for grant in settings["grants"]:
        key = (grant["enterprise"], str(uuid.UUID(grant["project"])))
        root = grant["root"]
        if not os.path.isabs(root) or root.startswith("//") or root != os.path.normpath(root):
            raise ValueError("invalid grant root")
        with project_root(root):
            # Validate without replacing the configured path with a followed symlink.
            pass
        if key in grants or any(os.path.commonpath((root, item["root"])) in (root, item["root"])
                                for item in grants.values()):
            raise ValueError("overlapping grants")
        readers, writers = grant.get("readers", []), grant.get("writers", [])
        if any(not isinstance(group, list) or any(not isinstance(name, str) or not name for name in group)
               for group in (readers, writers)):
            raise ValueError("invalid grant principals")
        grants[key] = {"root": root, "readers": set(readers), "writers": set(writers)}
    return grants


def connect(config_file):
    import re
    import ssl
    import time
    from urllib.error import HTTPError, URLError
    from urllib.parse import urlsplit
    from urllib.request import (HTTPSHandler, HTTPRedirectHandler, ProxyHandler, Request, build_opener)

    class NoRedirect(HTTPRedirectHandler):
        def redirect_request(self, req, fp, code, msg, headers, newurl):
            return None

    with open(config_file, encoding="utf-8") as config:
        settings = json.load(config)
    origin = urlsplit(settings["server"])
    loopback = (settings.get("allowLoopbackHttp") is True and origin.scheme == "http"
                and origin.hostname in {"127.0.0.1", "::1"})
    if ((origin.scheme != "https" and not loopback) or not origin.hostname or origin.path not in ("", "/")
            or origin.query or origin.fragment or origin.username is not None or origin.password is not None):
        raise ValueError("use an HTTPS origin")
    runtime_id = str(uuid.UUID(settings["runtimeId"]))
    token_path = settings["tokenFile"]
    private = os.lstat(token_path)
    if (not stat.S_ISREG(private.st_mode) or private.st_mode & 0o077 or private.st_uid != os.getuid()
            or private.st_size > 16384):
        raise ValueError("expected a private credential")
    with open(token_path, encoding="utf-8") as secret:
        token = secret.read(16384).strip()
        if token.startswith("{"):
            token = json.loads(token)["token"]
    if not re.fullmatch(r"[A-Za-z0-9_-]{43}", token):
        raise ValueError("invalid runtime credential")
    local_directory = settings.get("localDirectory", settings.get("defaultFilePath"))
    if local_directory is not None:
        if (not isinstance(local_directory, str) or not os.path.isabs(local_directory)
                or local_directory != os.path.normpath(local_directory) or len(local_directory) > 4096
                or any(ord(ch) < 32 or ord(ch) == 127 for ch in local_directory)):
            raise ValueError("invalid runtime local directory")
    grants = read_grants(settings)
    for grant in grants.values():
        for sensitive in (config_file, token_path):
            if os.path.commonpath([grant["root"], os.path.realpath(sensitive)]) == grant["root"]:
                raise ValueError("configuration must be outside project folders")
    tls = ssl.create_default_context(cafile=settings.get("caFile"))
    if local_directory is not None:
        os.chdir(local_directory)
    http = build_opener(ProxyHandler({}), NoRedirect(), HTTPSHandler(context=tls))
    endpoint = f"{origin.scheme}://{origin.netloc}/api/v1/public/runtime-connections/{runtime_id}/check-in"
    headers = {"Authorization": f"Bearer {token}"}

    def post(versioned=False, work_id=None, result=None):
        request_headers = dict(headers)
        if not versioned and local_directory is not None:
            result = json.dumps({"localDirectory": local_directory}).encode("utf-8")
            request_headers["Content-Type"] = "application/json"
        if versioned:
            request_headers[FILES_HEADER] = "1"
        if work_id is not None:
            request_headers[WORK_HEADER] = work_id
            request_headers["Content-Type"] = "application/octet-stream"
        return http.open(Request(endpoint, data=result or b"", headers=request_headers, method="POST"), timeout=10)

    next_check_in = 0.0
    while True:
        try:
            now = time.monotonic()
            if now >= next_check_in:
                try:
                    with post() as heartbeat:
                        if heartbeat.status != 204:
                            raise ValueError("invalid check-in response")
                except HTTPError as error:
                    # App Server runtimes use the bridge for presence. File claims still
                    # authenticate separately on this endpoint, even if presence is gone.
                    if error.code != 410:
                        raise
                    error.close()
                next_check_in = now + 30
            with post(versioned=True) as claim:
                if claim.status == 204:
                    time.sleep(1)
                    continue
                if claim.status != 200 or claim.headers.get_content_type() != "application/octet-stream":
                    raise ValueError("invalid claim response")
                work_id = str(uuid.UUID(claim.headers[WORK_HEADER]))
                body = claim.read(MAX_COMMAND + 1)
            if len(body) > MAX_COMMAND:
                raise ValueError("oversized command")
            result = json.dumps(execute_claim(body, runtime_id, grants), ensure_ascii=True).encode("ascii")
            if len(result) > MAX_RESULT:
                result = b'{"error":"INVALID_REQUEST"}'
            with post(versioned=True, work_id=work_id, result=result):
                pass
        except HTTPError as error:
            code = error.code
            error.close()
            if code in (401, 403):
                raise ValueError("runtime credential rejected") from None
            time.sleep(1)
        except (URLError, TimeoutError, OSError):
            time.sleep(1)


def bind_grant(config_file, project):
    """Local opt-in only. Never accept a root or a project name from a remote command."""
    with open(config_file, encoding="utf-8") as config:
        settings = json.load(config)
    runtime = str(uuid.UUID(settings["runtimeId"]))
    project = str(uuid.UUID(project))
    matches = [(key, grant) for key, grant in read_grants(settings).items() if key[1] == project]
    if len(matches) != 1:
        raise ValueError("ambiguous or missing project")
    (enterprise, _), grant = matches[0]
    ref = {"enterprise": enterprise, "runtime": runtime, "project": project}
    with project_root(grant["root"]) as root:
        try:
            manifest(root, ref, {"name": project}, True)
        except FileExistsError:
            manifest(root, ref, {}, False)


if __name__ == "__main__":
    if len(sys.argv) == 4 and sys.argv[1] == "--bind":
        try:
            bind_grant(sys.argv[2], sys.argv[3])
        except (ValueError, OSError, KeyError, TypeError, ProjectError):
            sys.exit("请检查项目授权、目录和已有项目绑定")
    elif len(sys.argv) == 3 and sys.argv[1] == "--connect":
        try:
            connect(sys.argv[2])
        except (ValueError, PermissionError, KeyError, TypeError, OSError):
            sys.exit("文件运行时配置、项目授权或连接不可用")
        except KeyboardInterrupt:
            pass
    elif len(sys.argv) == 3 and sys.argv[1] == "--list-folders":
        with project_root(sys.argv[2]) as directory:
            print(json.dumps([entry["name"] for entry in entries(directory) if entry["directory"]]))
    elif len(sys.argv) == 1:
        try:
            request = json.loads(sys.stdin.buffer.readline(MAX_COMMAND))
            response = response_for(request)
        except ValueError:
            response = {"error": "INVALID_REQUEST", "message": "项目参数或记录无效"}
        print(json.dumps(response, ensure_ascii=True), flush=True)
    else:
        sys.exit("usage: local_project.py [--connect CONFIG]")
