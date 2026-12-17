"""Serve scoped Codex JSON-RPC channels through an outbound SSE connection and HTTPS event batches."""

import base64
from contextlib import closing, suppress
import fcntl
import hashlib
import json
import os
from pathlib import Path
from queue import Empty, Full, Queue
import re
import shutil
import sqlite3
import stat
import subprocess
import tempfile
from threading import Event, Lock, Thread
from time import monotonic
from urllib.error import HTTPError, URLError
from urllib.request import HTTPRedirectHandler, Request, build_opener
from uuid import UUID, uuid4
from turn_images import DIRECTORY, image_format, published_output, screenshot

MAX_FRAME = 2 * 1024 * 1024
# Local Codex items may include inline images. Bound decoding separately from the wire limit.
MAX_STDIO_LINE = 16 * 1024 * 1024
IMAGE_CHUNK = 1024 * 1024  # Base64 characters. Leave room for the RPC and batch envelopes.
IMAGE_LIMIT = 16 * 1024 * 1024
THREAD_METHODS = {
    "thread/readState/update",
    "thread/read", "thread/resume", "thread/fork", "thread/name/set", "thread/turns/list", "thread/items/list",
    "turn/start", "turn/interrupt", "thread/items/read",
}
METHODS = THREAD_METHODS | {
    "initialize", "initialized", "config/read", "model/list", "project/list", "thread/list", "thread/start",
}


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def prediction_settings(token):
    request = Request("https://chatgpt.com/backend-api/wham/predictions/config",
                      headers={"Authorization": "Bearer " + token, "Accept": "application/json"})
    with build_opener(NoRedirect()).open(request, timeout=10) as response:
        return json.loads(response.read(MAX_FRAME))


def sample_suggestion(call, thread, turn, cwd):
    # Use the desktop account on this machine. Neither auth replies nor the prompt cross the bridge.
    account = call("account/read", {}).get("account") or {}
    if account.get("type") != "chatgpt":
        return {}
    auth = call("getAuthStatus", {"includeToken": True, "refreshToken": False})
    if auth.get("authMethod") != "chatgpt" or not auth.get("authToken"):
        return {}
    config = prediction_settings(auth["authToken"])
    if config.get("is_enabled") is not True or not isinstance(config.get("prompt"), str):
        return {}
    prompt = config.get("prompt_with_schema")
    if not isinstance(prompt, str) or not prompt.strip():
        prompt = config["prompt"] + (
            '\n\nReturn only JSON matching this schema: '
            '{"type":"object","properties":{"suggestion":{"type":["string","null"]}},'
            '"required":["suggestion"],"additionalProperties":false}.')
    resumed = call("thread/resume", {"threadId": thread, "excludeTurns": True, "cwd": cwd,
                                     "sandbox": "read-only", "approvalPolicy": "on-request"})
    current = resumed["thread"]
    if (current.get("id") != thread or current.get("cwd") != cwd
            or resumed.get("model") in (config.get("unsupported_models") or [])):
        return {}
    params = {"threadId": thread, "expectedTurnId": turn, "threadSource": "composer_predictions",
              "turnTrigger": "composer_predictions", "disableMcp": True, "prompt": prompt}
    if config.get("prediction_reasoning_effort"):
        params["effort"] = config["prediction_reasoning_effort"]
    result = call("thread/sample", params)
    if result.get("sourceTurnId") != turn:
        return {}
    return {"sourceTurnId": turn, "text": result.get("text")}


class TurnUpload:
    """Optional, locally configured uploads. Remote frames cannot supply a program or path."""

    def __init__(self, arguments, roots):
        client, config = (Path(p).resolve(strict=True) for p in arguments)
        self.config = config
        info = config.stat()
        content = config.read_bytes()
        settings = json.loads(content)
        self.directory = Path(settings["localDirectory"]).resolve(strict=True)
        if (not client.is_file() or not os.access(client, os.X_OK)
                or info.st_uid != os.getuid() or info.st_mode & 0o077
                or settings["mode"] != "upload" or not self.directory.is_dir()
                or not any(self.directory.is_relative_to(root) for root in roots)
                or any(path.is_relative_to(root) for path in (client, config) for root in roots)):
            raise ValueError("Invalid post-turn upload configuration")
        self.digest = hashlib.sha256(content).digest()
        self.command = (str(client), "sync", str(config))
        self.pending = Event()
        Thread(target=self.run, name="summer-turn-upload", daemon=True).start()

    def schedule(self, directory):
        if directory and Path(directory) == self.directory:
            self.pending.set()

    def run(self):
        while self.pending.wait():
            self.pending.clear()
            try:
                if hashlib.sha256(self.config.read_bytes()).digest() != self.digest:
                    print("同步配置已变化，请重新启动连接器", flush=True)
                    continue
                result = subprocess.run(self.command, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                        stderr=subprocess.DEVNULL, timeout=3600)
                print("执行后同步已完成" if result.returncode == 0 else "执行后同步未完成，请检查客户端", flush=True)
            except (OSError, subprocess.TimeoutExpired):
                print("执行后同步不可用，请检查客户端", flush=True)


class Worker:
    def __init__(self, executable, home, roots, stop, allow_full_access=False, upload=None):
        self.upload = upload
        self.executable = executable
        self.home = home
        self.roots = tuple(roots)
        self.stop = stop
        self.allow_full_access = allow_full_access
        self.outbound = Queue(64)
        self.channels = {}
        self.threads = {}
        self.sampling = set()
        self.mutex = Lock()
        self.command_ack = 0

    def directory(self, value):
        try:
            path = Path(value)
            if path.is_absolute() and path.resolve(strict=True) == path and path.is_dir():
                return path if any(path.is_relative_to(root) for root in self.roots) else None
        except (OSError, TypeError, ValueError):
            pass
        return None

    def project_folders(self, params):
        root = self.directory(params["root"])
        path = self.directory(params["path"])
        if root is None or path is None or not path.is_relative_to(root):
            return {"valid": False}
        if any(part.startswith(".") for part in path.relative_to(root).parts):
            return {"valid": False}
        # Open each component relative to its parent so a path swap cannot follow a symlink.
        fd = os.open(path.anchor, DIRECTORY)
        try:
            for part in path.parts[1:]:
                child = os.open(part, DIRECTORY, dir_fd=fd)
                os.close(fd)
                fd = child
            folders = []
            if params["listChildren"]:
                with os.scandir(fd) as entries:
                    folders = sorted(entry.name for entry in entries if not entry.name.startswith(".")
                                     and "\\" not in entry.name and all(ord(c) >= 32 for c in entry.name)
                                     and entry.is_dir(follow_symlinks=False))
            return {"valid": True, "folders": folders}
        finally:
            os.close(fd)

    def work(self, packet):
        channel = packet["channel"]
        action = packet["kind"]
        if action == "open":
            if channel in self.channels:
                return
            if len(self.channels) >= 12:
                self.push(channel, "closed", None)
                return
            self.channels[channel] = Connection(self, channel)
        elif action == "close":
            connection = self.channels.pop(channel, None)
            if connection:
                connection.close()
        elif action == "frame" and channel in self.channels:
            self.channels[channel].send(packet["frame"])

    def push(self, channel, kind, frame):
        packet = {"channel": channel, "kind": kind}
        # Older Summer servers require the frame to be absent on a close notification.
        if kind != "closed":
            packet["frame"] = frame
        try:
            self.outbound.put(packet, timeout=2)
        except Full:
            self.stop.set()

    def writer_busy(self, thread_id):
        # A loaded desktop thread can have an exclusive writer even between turns.
        # Never create or remove lock files. A stale file by itself means nothing.
        try:
            if str(UUID(thread_id)) != thread_id or thread_id in self.sampling:
                return False
            path = self.home / "thread-writer-locks" / (thread_id + ".lock")
            fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
            try:
                fcntl.flock(fd, fcntl.LOCK_SH | fcntl.LOCK_NB)
            except BlockingIOError:
                return True
            finally:
                os.close(fd)
        except (OSError, ValueError, AttributeError, TypeError):
            pass  # Other Codex versions may not expose locks. Resume remains authoritative.
        return False

    def activity(self):
        db = self.home / "sqlite/codex.db"
        if not db.exists():
            return []
        with sqlite3.connect(db.as_uri() + "?mode=ro", uri=True, timeout=1) as conn:
            if conn.execute("SELECT 1 FROM sqlite_master WHERE name='active_chat_turns' AND type='table'").fetchone():
                with self.mutex:
                    return [row[0] for row in conn.execute("SELECT DISTINCT thread_id FROM active_chat_turns")
                            if row[0] in self.threads]
        return []

    def pin_settings(self, conn):
        settings = dict(conn.execute(
            "SELECT key, value FROM settings WHERE scope='global' AND key IN "
            "('pinned-project-ids', 'app-server-project-id-by-legacy-project-id-by-host')"))
        pins = json.loads(settings.get("pinned-project-ids", "[]"))
        hosts = json.loads(settings.get("app-server-project-id-by-legacy-project-id-by-host", "{}"))
        aliases = hosts.get("local:" + str(self.home), {})
        if (not isinstance(pins, list) or not all(isinstance(key, str) for key in pins)
                or not isinstance(aliases, dict) or not all(isinstance(v, str) for v in aliases.values())):
            raise ValueError("Incompatible desktop settings")
        return pins, aliases

    def project_pins(self):
        # project/list exposes project order, not the desktop's separate pinned section.
        db = self.home / ".codex-global-state.sqlite"
        try:
            if not db.is_file():
                return {}
            with closing(sqlite3.connect(db.as_uri() + "?mode=ro", uri=True, timeout=0.1)) as conn:
                pins, aliases = self.pin_settings(conn)
            return {aliases.get(key, key): i for i, key in enumerate(pins)}
        except (sqlite3.Error, OSError, ValueError, TypeError, AttributeError, RecursionError):
            pass  # Missing or incompatible desktop settings must not block project/list.
        return {}

    def set_project_pin(self, project, pinned):
        db = self.home / ".codex-global-state.sqlite"
        if not db.is_file() or db.is_symlink():
            raise ValueError("Desktop settings unavailable")
        with closing(sqlite3.connect(db.as_uri() + "?mode=rw", uri=True, timeout=1)) as conn, conn:
            conn.execute("BEGIN IMMEDIATE")
            pins, aliases = self.pin_settings(conn)
            remaining = [key for key in pins if aliases.get(key, key) != project]
            if (len(remaining) != len(pins)) == pinned:
                return
            if pinned:
                matches = [key for key, value in aliases.items() if value == project]
                if len(matches) != 1:
                    raise ValueError("No unique desktop project")
                remaining.insert(0, matches[0])
            conn.execute("INSERT INTO settings(scope,key,value) VALUES ('global','pinned-project-ids',?) "
                         "ON CONFLICT(scope,key) DO UPDATE SET value=excluded.value", (json.dumps(remaining),))

    def close(self):
        for connection in self.channels.values():
            connection.close()
        self.channels.clear()


class InputImages:
    """Codex desktop reopens the original localImage paths from its turn history."""

    def __init__(self, home, thread):
        if not re.fullmatch(r"[A-Za-z0-9_-]{1,128}", thread):
            raise ValueError
        root = home / "summer-input-images"
        for directory in (root, root / thread):
            directory.mkdir(mode=0o700, exist_ok=True)
            info = directory.lstat()
            if not stat.S_ISDIR(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
                raise ValueError
        self.thread = thread
        self.directory = Path(tempfile.mkdtemp(prefix="turn-", dir=root / thread))
        self.paths = []
        self.current = None
        self.total = 0
        self.consumed = False
        self.rejected = False

    def append(self, params):
        if self.consumed or set(params) != {"threadId", "index", "offset", "size", "chunk"}:
            raise ValueError
        index, offset, size, chunk = (params[k] for k in ("index", "offset", "size", "chunk"))
        if (params["threadId"] != self.thread or not all(type(v) is int for v in (index, offset, size))
                or index != len(self.paths) or index >= 8 or not 0 < size <= IMAGE_LIMIT
                or not isinstance(chunk, str) or not 0 < len(chunk) <= IMAGE_CHUNK):
            raise ValueError
        data = base64.b64decode(chunk, validate=True)
        if not data or offset + len(data) > size:
            raise ValueError
        if self.current is None:
            if offset != 0 or self.total + size > 2 * IMAGE_LIMIT:
                raise ValueError
            suffix = image_format(data)
            if not suffix:
                raise ValueError
            self.current = (self.directory / f"{index}.{suffix}").open("xb")
            os.fchmod(self.current.fileno(), 0o600)
            self.size = size
        if size != self.size or offset != self.current.tell():
            raise ValueError
        self.current.write(data)
        offset = self.current.tell()
        if offset == size:
            self.current.close()
            self.paths.append(self.current.name)
            self.current = None
            self.total += size
        return {"index": index, "offset": offset}

    def ready(self, thread, count):
        return (thread == self.thread and not self.consumed and self.current is None
                and type(count) is int and 0 < count == len(self.paths))

    def close(self):
        try:
            if self.current is not None:
                self.current.close()
        finally:
            # Losing the reply does not mean Codex failed to record the turn.
            if not self.consumed or self.rejected:
                shutil.rmtree(self.directory)


class Connection:
    def __init__(self, worker, channel):
        self.worker = worker
        self.channel = channel
        self.pending = {}
        self.server_requests = set()
        self.closed = False
        self.process = None
        self.reader = None
        self.sampling_thread = None
        self.new_branch = None
        self.image = None
        self.download = None
        self.open_thread = None
        self.submitted_turn = None
        self.read_thread = None
        self.read_revision = None
        self.project_roots = {}
        self.input_images = None

    def start(self, target=None):
        self.process = subprocess.Popen(
            [self.worker.executable, "app-server", "--listen", "stdio://"], cwd=self.worker.roots[0],
            env={**os.environ, "CODEX_HOME": str(self.worker.home)},
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
        )
        self.reader = Thread(target=target or self.read, daemon=True)
        self.reader.start()

    def reply(self, identifier, result=None):
        if identifier is None:
            return
        message = {"id": identifier, "result": result} if result is not None else {
            "id": identifier, "error": {"code": -32000, "message": "Operation outside the approved Codex runtime"},
        }
        self.worker.push(self.channel, "frame", message)

    def suggest(self, identifier, thread, turn, cwd):
        # This channel owns a private stdio process. Never forward raw frames from it.
        def call(method, params):
            frame = {"method": method, "params": params}
            if method != "initialized":
                frame["id"] = str(uuid4())
            self.process.stdin.write(json.dumps(frame).encode() + b"\n")
            self.process.stdin.flush()
            if "id" not in frame:
                return
            while not self.closed:
                line = self.process.stdout.readline(MAX_FRAME + 1)
                if not line or len(line) > MAX_FRAME:
                    break
                reply = json.loads(line)
                if reply.get("id") == frame["id"] and "method" not in reply:
                    return reply["result"]
            raise OSError("Codex disconnected")

        result = {}
        try:
            call("initialize", {"clientInfo": {"name": "summer_development", "version": "1.0.0"},
                                "capabilities": {"experimentalApi": True}})
            call("initialized", {})
            result = sample_suggestion(call, thread, turn, cwd)
        except (OSError, ValueError, KeyError, TypeError, AttributeError):
            pass  # Suggestions are optional.
        if not self.closed:
            self.reply(identifier, result)

    def send(self, frame):
        method = frame.get("method")
        identifier = frame.get("id")
        params = frame.get("params") or {}
        if self.sampling_thread is not None:
            self.reply(identifier)
            return
        if method == "summer/image/upload":
            thread = params.get("threadId") if isinstance(params, dict) else None
            if identifier is None or not thread or thread != self.open_thread:
                self.reply(identifier)
                return
            try:
                if self.input_images is None:
                    self.input_images = InputImages(self.worker.home, thread)
                self.reply(identifier, self.input_images.append(params))
            except (ValueError, OSError):
                self.reply(identifier)
            return
        if method == "summer/file/next":
            result = None
            if self.download is not None:
                output, thread = self.download
                try:
                    if (thread == self.read_thread and self.worker.threads.get(thread[0]) == thread[1]
                            and self.worker.directory(thread[1]) and isinstance(params, dict) and set(params) == {"offset"}):
                        result = output.chunk(params["offset"])
                except (OSError, ValueError):
                    pass
                if not result or output.stream.tell() == output.info.st_size:
                    self.close_download()
            self.reply(identifier, result)
            return
        if method == "summer/image/next":
            with self.worker.mutex:
                if self.image is None or params != {"offset": self.image[1]}:
                    self.reply(identifier)
                    return
                data, offset = self.image
                self.reply(identifier, {"chunk": self.image_chunk(data, offset)})
            return
        if method == "summer/suggest":
            thread = params.get("threadId") if isinstance(params, dict) else None
            turn = params.get("expectedTurnId") if isinstance(params, dict) else None
            with self.worker.mutex:
                cwd = self.worker.threads.get(thread) if isinstance(thread, str) else None
            if self.process or not isinstance(turn, str) or not turn or not self.worker.directory(cwd):
                self.reply(identifier)
                return
            with self.worker.mutex:
                if thread in self.worker.sampling or self.worker.writer_busy(thread):
                    self.reply(identifier, {})
                    return
                self.worker.sampling.add(thread)
                self.sampling_thread = thread
            try:
                self.start(lambda: self.suggest(identifier, thread, turn, str(cwd)))
            except OSError:
                self.reply(identifier, {})
            return
        if method == "summer/projectPin":
            try:
                project = params["projectId"]
                if (set(params) != {"projectId", "pinned"} or not isinstance(params["pinned"], bool)
                        or not any(self.worker.directory(root) for root in self.project_roots.get(project, ()))):
                    raise ValueError("Project outside workspace")
                self.worker.set_project_pin(project, params["pinned"])
                self.reply(identifier, {"pinned": params["pinned"]})
            except (KeyError, TypeError, ValueError, OSError, sqlite3.Error, AttributeError, RecursionError):
                self.reply(identifier)
            return
        if method == "summer/activeThreads":
            try:
                self.reply(identifier, {"ids": self.worker.activity()})
            except sqlite3.Error:
                self.reply(identifier)
            return
        if method == "summer/projectFolders":
            try:
                self.reply(identifier, self.worker.project_folders(params))
            except (KeyError, TypeError, ValueError, OSError):
                self.reply(identifier, {"valid": False})
            return
        with self.worker.mutex:
            if method is None:
                if identifier not in self.server_requests:
                    return
                self.server_requests.remove(identifier)
            elif not self.allowed(method, params):
                self.reply(identifier)
                return
            elif method == "turn/start" and self.input_images is not None:
                params = dict(params)
                del params["summerImageCount"]
                params["input"] = params["input"] + [
                    {"type": "localImage", "path": path} for path in self.input_images.paths]
                frame = {**frame, "params": params}
                self.pending[identifier] = method
            elif identifier is not None:
                if method == "project/list" and params.get("summerCatalog") is True:
                    frame = {**frame, "params": {k: v for k, v in params.items() if k != "summerCatalog"}}
                    method = "summer/catalog"
                if method == "thread/name/set":
                    self.new_branch = None
                if method in ("summer/image/screenshot", "summer/file/read"):
                    # Only Codex can supply the answer, working directory and turn timestamps.
                    query = {"threadId": params["threadId"], "itemsView": "summary",
                             "limit": 10, "sortDirection": "desc"}
                    if "cursor" in params:
                        query["cursor"] = params["cursor"]
                    frame = {"id": identifier, "method": "thread/turns/list", "params": query}
                self.pending[identifier] = ((method, params) if method in
                                            ("thread/items/read", "summer/image/screenshot", "summer/file/read") else method)
        try:
            data = json.dumps(frame, ensure_ascii=False).encode("utf-8")
            if len(data) > MAX_FRAME:
                self.reply(identifier)
                return
            if self.process is None:
                self.start()
            self.process.stdin.write(data + b"\n")
            if method == "turn/start" and self.input_images is not None:
                self.input_images.consumed = True
            self.process.stdin.flush()
        except OSError:
            self.worker.push(self.channel, "closed", None)

    def allowed(self, method, params):
        if method in ("summer/image/screenshot", "summer/file/read") and isinstance(params, dict):
            key, prefix = ("fileId", "file-") if method == "summer/file/read" else ("imageId", "shot-")
            return (set(params) - {"cursor"} == {"threadId", "turnId", key}
                    and all(isinstance(v, str) and v for v in params.values())
                    and self.read_thread is not None and self.read_thread[0] == params["threadId"]
                    and self.worker.threads.get(params["threadId"]) == self.read_thread[1]
                    and re.fullmatch(prefix + r"[0-9a-f]{64}", params[key]) is not None)
        if method not in METHODS or not isinstance(params, dict):
            return False
        get_directory = self.worker.directory
        cwd = params.get("cwd")
        if cwd is not None and not get_directory(cwd):
            return False
        if method == "config/read" and params != {"includeLayers": False}:
            return False
        if method == "thread/readState/update":
            if (not self.read_thread or not self.read_revision or params != {
                    "threadId": self.read_thread[0], "operation": {"type": "read"},
                    "expectedRevision": self.read_revision}):
                return False
        if method == "thread/items/read":
            # Never expose a general tool-output reader or a filesystem path to Summer.
            ids = params.get("itemIds")
            if (set(params) != {"threadId", "turnId", "itemIds"}
                    or not isinstance(params["threadId"], str) or not isinstance(params["turnId"], str)
                    or not isinstance(ids, list) or len(ids) != 1
                    or not isinstance(ids[0], str) or not 0 < len(ids[0]) <= 256):
                return False
        if method == "thread/name/set":
            # A branch can be named once, on the connection that created it.
            if (not self.new_branch or set(params) != {"threadId", "name"}
                    or params["threadId"] != self.new_branch or not isinstance(params["name"], str)
                    or not 0 < len(params["name"]) <= 100):
                return False
        if method == "thread/fork":
            # The native path override takes precedence over threadId. Accept only
            # a persisted branch of an admitted source, with no automatic goal run.
            if (set(params) != {"threadId", "lastTurnId", "cwd", "excludeTurns", "deferGoalContinuation"}
                    or not cwd or params["excludeTurns"] is not True or params["deferGoalContinuation"] is not True):
                return False
            try:
                if any(str(UUID(params[k])) != params[k] for k in ("threadId", "lastTurnId")):
                    return False
            except (ValueError, TypeError, AttributeError):
                return False
        if method in ("thread/start", "thread/resume"):
            policy = (params.get("sandbox"), params.get("approvalPolicy"))
            scoped = policy in (("read-only", "on-request"), ("workspace-write", "on-request"))
            full = self.worker.allow_full_access and policy == ("danger-full-access", "never")
            if not cwd or not (scoped or full):
                return False
        if method in THREAD_METHODS:
            home = self.worker.threads.get(params.get("threadId"))
            if home is None or not get_directory(home) or (cwd and cwd != home):
                return False
        if method == "turn/start":
            sandbox = params.get("sandboxPolicy") or {}
            if sandbox == {"type": "dangerFullAccess"}:
                if not self.worker.allow_full_access or params.get("approvalPolicy") != "never":
                    return False
            elif sandbox.get("type") not in ("readOnly", "workspaceWrite"):
                return False
            if sandbox.get("networkAccess") or any(
                not get_directory(path) for path in sandbox.get("writableRoots", [])
            ):
                return False
            inputs = params.get("input", [])
            if not isinstance(inputs, list) or any(not isinstance(item, dict) or item.get("type") != "text" for item in inputs):
                return False
            if self.input_images is not None:
                return (bool(inputs) and self.open_thread == params["threadId"]
                        and self.input_images.ready(params["threadId"], params.get("summerImageCount")))
            if "summerImageCount" in params:
                return False
        return True

    def image_chunk(self, data, offset):
        end = offset + IMAGE_CHUNK
        self.image = (data, end) if end < len(data) else None
        return data[offset:end]

    def image_reply(self, identifier, params, result):
        self.image = None
        rows = result.get("data", [])
        if len(rows) == 1 and rows[0].get("turnId") == params["turnId"]:
            item = rows[0].get("item", {})
            data = item.get("result")
            if (item.get("type") == "imageGeneration" and item.get("status") == "completed"
                    and item.get("id") == params["itemIds"][0] and isinstance(data, str) and data):
                image = {key: item[key] for key in ("id", "type", "status")}
                image["result"] = self.image_chunk(data, 0)
                return {"id": identifier, "result": {"length": len(data), "data": [
                    {"turnId": params["turnId"], "item": image}]}}
        return {"id": identifier, "result": {"data": []}}

    def close_download(self):
        if self.download is not None:
            self.download[0].close()
            self.download = None

    def output_reply(self, identifier, params, result):
        self.close_download()
        self.image = None
        thread = self.read_thread
        root = self.worker.directory(thread[1]) if thread and thread[0] == params["threadId"] else None
        if root is None:
            return {"id": identifier, "result": {}}
        for turn in result.get("data", []):
            if turn.get("id") != params["turnId"]:
                continue
            if "fileId" in params:
                try:
                    output = published_output(root, turn, params["fileId"], document=True)
                    if output is None:
                        return {"id": identifier, "result": {}}
                    self.download = (output, thread)
                    first = output.first()
                    if output.stream.tell() == output.info.st_size:
                        self.close_download()
                except OverflowError:
                    first = {"tooLarge": True}
                except (ValueError, OSError):
                    self.close_download()
                    return {"id": identifier, "result": {}}
                return {"id": identifier, "result": {"turnId": turn["id"], "fileId": params["fileId"], **first}}
            raw = screenshot(root, turn, params["imageId"])
            if not raw:
                return {"id": identifier, "result": {}}
            data = base64.b64encode(raw).decode("ascii")
            return {"id": identifier, "result": {"turnId": turn["id"], "imageId": params["imageId"],
                    "length": len(data), "chunk": self.image_chunk(data, 0)}}
        return {"id": identifier, "result": {"nextCursor": result.get("nextCursor")}}

    def filter(self, frame):
        result = frame.get("result")
        with self.worker.mutex:
            identifier = frame.get("id")
            if frame.get("method") and identifier is not None:
                self.server_requests.add(identifier)
            method = self.pending.pop(identifier, None) if "method" not in frame else None
        # Reading an image should never hold the worker lock across other channels.
        if isinstance(method, tuple) and method[0] in ("summer/image/screenshot", "summer/file/read") and isinstance(result, dict):
            return self.output_reply(identifier, method[1], result)
        pins = self.worker.project_pins() if method == "project/list" else {}
        with self.worker.mutex:
            if method == "turn/start" and self.input_images is not None and "error" in frame:
                self.input_images.rejected = True
            if isinstance(method, tuple) and isinstance(result, dict):
                return self.image_reply(identifier, method[1], result)
            if method == "config/read" and isinstance(result, dict):
                config = result.get("config", {})
                return {"id": identifier, "result": {"config": {
                    name: config[name] for name in ("model", "model_reasoning_effort") if name in config
                }}}
            if method in ("project/list", "summer/catalog") and isinstance(result, dict):
                rows = []
                for project in result.get("data", []):
                    roots = [r for r in project.get("roots", []) if self.worker.directory(r.get("path"))]
                    if roots or method == "summer/catalog":
                        if method == "project/list":
                            self.project_roots[project["id"]] = [root["path"] for root in roots]
                        rows.append({"id": project["id"], "name": project["name"],
                                     "roots": [{"path": root["path"]} for root in roots]})
                        if project["id"] in pins:
                            rows[-1]["summerPinPosition"] = pins[project["id"]]
                result["data"] = rows
            elif method == "thread/list" and isinstance(result, dict):
                result["data"] = [
                    {**thread, "summerWriterBusy": self.worker.writer_busy(thread["id"])}
                    for thread in result.get("data", []) if self.admit(thread)
                ]
                if isinstance(result.get("readStates"), dict):
                    states = result["readStates"]
                    result["readStates"] = {t["id"]: states[t["id"]] for t in result["data"] if t["id"] in states}
            elif method == "thread/items/list" and isinstance(result, dict):
                for entry in result.get("data", []):
                    omit_image_data(entry.get("item"))
            elif method == "thread/turns/list" and isinstance(result, dict):
                for turn in result.get("data", []):
                    omit_turn_images(turn)
            elif method in ("thread/start", "thread/resume", "thread/read", "thread/fork") and isinstance(result, dict):
                if not self.admit(result.get("thread", {})):
                    return {"id": identifier, "error": {"code": -32000, "message": "Codex thread is outside the approved workspace"}}
                if method == "thread/fork":
                    self.new_branch = result["thread"]["id"]
                if method == "thread/read":
                    self.read_thread = (result["thread"]["id"], result["thread"]["cwd"])
                    self.read_revision = (result.get("readState") or {}).get("revision")
                if method in ("thread/start", "thread/resume"):
                    self.open_thread = result["thread"]["id"]
                for turn in result["thread"].get("turns", []):
                    omit_turn_images(turn)
            elif method == "turn/start" and isinstance(result, dict):
                turn = result.get("turn", {})
                omit_turn_images(turn)
                self.submitted_turn = turn.get("id")
        if frame.get("method") in ("item/started", "item/completed"):
            omit_image_data(frame["params"].get("item"))
        elif frame.get("method") in ("turn/started", "turn/completed"):
            params = frame["params"]
            turn = params["turn"]
            omit_turn_images(turn)
            if (frame["method"] == "turn/completed" and self.worker.upload and self.open_thread
                    and params.get("threadId") == self.open_thread and self.submitted_turn
                    and turn.get("id") == self.submitted_turn):
                self.submitted_turn = None
                if turn.get("status") == "completed":
                    self.worker.upload.schedule(self.worker.threads.get(self.open_thread))
        return frame

    def admit(self, thread):
        if not self.worker.directory(thread.get("cwd")) or not isinstance(thread.get("id"), str):
            return False
        self.worker.threads[thread["id"]] = thread["cwd"]
        return True

    def read(self):
        try:
            while not self.closed and not self.worker.stop.is_set():
                data = self.process.stdout.readline(MAX_STDIO_LINE + 1)
                if not data or len(data) > MAX_STDIO_LINE or not data.endswith(b"\n"):
                    break
                frame = json.loads(data)
                if not isinstance(frame, dict):
                    break
                filtered = self.filter(frame)
                if len(data) > MAX_FRAME and len(json.dumps(filtered, ensure_ascii=False).encode("utf-8")) > MAX_FRAME:
                    break
                self.worker.push(self.channel, "frame", filtered)
        except (OSError, TypeError, ValueError, AttributeError, KeyError):
            pass
        finally:
            if not self.closed:
                self.worker.push(self.channel, "closed", None)

    def close(self):
        self.closed = True
        try:
            self.close_process()
        finally:
            self.close_download()
            if self.input_images is not None:
                self.input_images.close()
                self.input_images = None
            if self.sampling_thread is not None:
                with self.worker.mutex:
                    self.worker.sampling.discard(self.sampling_thread)

    def close_process(self):
        if self.process is None:
            return
        with suppress(OSError):
            self.process.stdin.close()
        if self.process.poll() is None:
            self.process.terminate()
            try:
                self.process.wait(timeout=3)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait()
        self.reader.join(timeout=3)
        self.process.stdout.close()


def omit_turn_images(turn):
    for item in turn.get("items", []):
        omit_image_data(item)


def omit_image_data(item):
    # Recent steps and turn status only use metadata. The original image stays in Codex.
    if isinstance(item, dict) and item.get("type") == "imageGeneration":
        item.pop("result", None)
    elif isinstance(item, dict) and item.get("type") == "userMessage":
        for part in item.get("content", []):
            if part.get("type") in ("image", "localImage"):
                part.pop("url", None)
                part.pop("path", None)


def read_commands(response, worker, report_stop):
    sequence = None
    packet = None
    while not worker.stop.is_set() and not report_stop.is_set():
        raw = response.readline(MAX_FRAME + 1024)
        if not raw or not raw.endswith(b"\n"):
            raise OSError("Codex SSE stream ended")
        line = raw.rstrip(b"\r\n")
        if line.startswith(b"id:"):
            sequence = int(line[3:].strip())
        elif line.startswith(b"data:"):
            packet = json.loads(line[5:])
        elif not line and packet is not None:
            if sequence is None or sequence > worker.command_ack + 1:
                raise ValueError("Invalid Codex command sequence")
            if sequence > worker.command_ack:
                worker.work(packet)
                worker.command_ack = sequence
            sequence = packet = None


def upload_events(url, headers, client, session, worker, opener, report_stop, denied):
    sequence = 1
    packets = []
    last_command_ack = -1
    last_sent = 0
    while not worker.stop.is_set() and not report_stop.is_set():
        if not packets:
            try:
                packets.append(worker.outbound.get(timeout=0.2))
                while len(packets) < 3:
                    packets.append(worker.outbound.get_nowait())
            except Empty:
                pass
        command_ack = worker.command_ack
        if not packets and command_ack == last_command_ack and monotonic() - last_sent < 10:
            continue
        payload = json.dumps({"client": client, "session": session, "commandAck": command_ack,
                              "firstSequence": sequence, "packets": packets}, ensure_ascii=False).encode("utf-8")
        try:
            with opener.open(Request(url, data=payload, headers=headers, method="POST"), timeout=8) as response:
                ack = json.loads(response.read(128))
            if type(ack) is not int or ack != sequence + len(packets) - 1:
                raise ValueError("Invalid Codex event acknowledgement")
        except HTTPError as failure:
            status = failure.code
            failure.close()
            if status in (401, 403):
                denied.set()
            if status < 500 and status != 429:
                worker.stop.set()
                return
            worker.stop.wait(1)
            continue
        except (OSError, URLError, ValueError):
            worker.stop.wait(1)
            continue
        sequence = ack + 1
        packets.clear()
        last_command_ack = command_ack
        last_sent = monotonic()


def run_execution(url, token, executable, home, roots, opener, stop, trigger=None):
    if not url.startswith("https://"):
        raise ValueError("Codex 执行通道须使用 HTTPS")
    codex_url = url.removesuffix("/check-in") + "/codex"
    headers = {"Authorization": "Bearer " + token}
    event_headers = {**headers, "Content-Type": "application/octet-stream"}
    denied = Event()
    while not stop.is_set() and not denied.is_set():
        worker = Worker(executable, home, roots, Event(), upload=trigger)
        client = str(uuid4())
        stream_headers = {**headers, "Accept": "text/event-stream", "X-Codex-Client": client}
        upload = None
        try:
            while not stop.is_set() and not worker.stop.is_set():
                try:
                    with opener.open(Request(codex_url + "/commands", headers=stream_headers), timeout=15) as response:
                        session = response.headers.get("X-Codex-Session")
                        if not session or session != stream_headers.get("X-Codex-Session", session):
                            break
                        if upload is None:
                            stream_headers["X-Codex-Session"] = session
                            upload = Thread(target=upload_events, daemon=True, args=(
                                codex_url + "/events", event_headers, client, session, worker, opener, stop, denied))
                            upload.start()
                        print("Codex HTTPS SSE 执行通道已连接", flush=True)
                        read_commands(response, worker, stop)
                except HTTPError as failure:
                    status = failure.code
                    failure.close()
                    print(f"Codex HTTPS SSE 执行通道 HTTP {status}", flush=True)
                    if status in (401, 403):
                        denied.set()
                    if status < 500 and status != 429:
                        break
                except (OSError, URLError):
                    print("Codex HTTPS SSE 执行通道断开，等待重新连接", flush=True)
                except (KeyError, TypeError, ValueError):
                    print("Codex HTTPS SSE 执行消息无效", flush=True)
                    break
                stop.wait(1)
        finally:
            worker.stop.set()
            if upload is not None:
                upload.join(timeout=9)
            worker.close()
        stop.wait(5)


def run_legacy_execution(url, token, executable, home, roots, opener, stop, trigger=None):
    if not url.startswith("https://"):
        raise ValueError("Codex 执行通道须使用 HTTPS")
    exchange_url = url.removesuffix("/check-in") + "/codex"
    headers = {"Authorization": "Bearer " + token, "Content-Type": "application/octet-stream"}
    while not stop.is_set():
        worker = Worker(executable, home, roots, stop, upload=trigger)
        client = str(uuid4())
        reported = False
        try:
            while not stop.is_set():
                packets = []
                for _ in range(3):
                    try:
                        packets.append(worker.outbound.get_nowait() if packets else worker.outbound.get(timeout=0.15))
                    except Empty:
                        break
                payload = json.dumps({"client": client, "packets": packets}, ensure_ascii=False).encode("utf-8")
                with opener.open(Request(exchange_url, data=payload, headers=headers, method="POST"), timeout=8) as response:
                    incoming = json.loads(response.read(8 * 1024 * 1024 + 1))
                if not isinstance(incoming, list):
                    raise ValueError("invalid server batch")
                if not reported:
                    print("Codex HTTPS 执行通道已连接", flush=True)
                    reported = True
                for packet in incoming:
                    worker.work(packet)
        except HTTPError as failure:
            status = failure.code
            failure.close()
            print(f"Codex HTTPS 执行通道 HTTP {status}", flush=True)
            if status in (401, 403):
                return
        except (OSError, URLError, TimeoutError, AttributeError, KeyError, TypeError, ValueError):
            print("Codex HTTPS 执行通道断开，等待重新连接", flush=True)
        finally:
            worker.close()
        stop.wait(13)
