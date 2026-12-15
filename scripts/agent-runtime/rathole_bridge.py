"""Loopback Codex bridge for a private rathole forwarding rule."""

import argparse
from contextlib import suppress
import hashlib
import hmac
import json
from pathlib import Path
from queue import Empty
import socket
import struct
from threading import Event, Thread
from time import monotonic
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener
from uuid import uuid4

from execute import TurnUpload, Worker

MAX_FRAME = 8 * 1024 * 1024
MAX_PACKETS = 32  # RemoteCodexChannel.MAX_BATCH
# Reserve space for two UUIDs, sequence numbers and the rest of the JSON envelope.
MAX_BATCH_BYTES = MAX_FRAME - 512


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, msg, headers, newurl):
        return None


def report_forward(url, token, port, stop):
    opener = build_opener(NoRedirect())
    request = Request(url, json.dumps({"appServerAddress": f"tcp://127.0.0.1:{port}"}).encode(),
                      {"Authorization": f"Bearer {token}", "Content-Type": "application/json"}, method="PUT")
    while not stop.is_set():
        try:
            with opener.open(request, timeout=5) as response:
                outcome = json.load(response)
                print(f"App Server forwarding rule {outcome['id']} reported (revision {outcome['version']})", flush=True)
                return
        except HTTPError as error:
            print(f"App Server forwarding report returned HTTP {error.code}", flush=True)
            error.close()
        except (OSError, ValueError, KeyError):
            print("App Server forwarding report unavailable", flush=True)
        stop.wait(5)


def read_frame(stream):
    size = stream.read(4)
    if len(size) != 4:
        raise EOFError
    count = struct.unpack("!I", size)[0]
    if not 0 < count <= MAX_FRAME:
        raise ValueError("Invalid rathole Codex frame size")
    data = stream.read(count)
    if len(data) != count:
        raise EOFError
    return json.loads(data)


def encode(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode("utf-8")


def write_payload(conn, data):
    if len(data) > MAX_FRAME:
        raise ValueError("Rathole Codex frame too large")
    conn.sendall(struct.pack("!I", len(data)) + data)


def write_frame(conn, message):
    write_payload(conn, encode(message))


class Bridge:
    def __init__(self, executable, home, roots, key, runtime_token, allow_full_access=False, upload=None):
        self.upload = upload
        self.executable = executable
        self.home = home
        self.roots = roots
        self.key = key
        self.allow_full_access = allow_full_access
        self.runtime_token = runtime_token
        self.worker = None
        self.reset()

    def reset(self):
        if self.worker is not None:
            self.worker.stop.set()
            self.worker.close()
        self.worker = Worker(self.executable, self.home, self.roots, Event(), allow_full_access=self.allow_full_access, upload=self.upload)
        self.client = str(uuid4())
        self.session = None
        self.sequence = 1
        self.pending = []
        self.carry = None

    def close(self):
        self.worker.stop.set()
        self.worker.close()

    def collect_batch(self):
        # Send the first packet immediately. Only combine packets that are already queued.
        try:
            packet = self.carry or encode(self.worker.outbound.get(timeout=0.1))
            self.carry = None
            size = 0
            while True:
                if self.pending and size + len(packet) > MAX_BATCH_BYTES:
                    self.carry = packet
                    return
                self.pending.append(packet)
                size += len(packet) + 1
                if len(self.pending) == MAX_PACKETS:
                    return
                packet = encode(self.worker.outbound.get_nowait())
        except Empty:
            return

    def send_events(self, conn, done, acknowledged):
        last_sent = 0
        last_command_ack = -1
        try:
            while not done.is_set() and not self.worker.stop.is_set():
                if not self.pending:
                    self.collect_batch()
                command_ack = self.worker.command_ack
                if not self.pending and command_ack == last_command_ack and monotonic() - last_sent < 8:
                    continue
                acknowledged.clear()
                header = encode({"client": self.client, "session": self.session, "commandAck": command_ack,
                                 "firstSequence": self.sequence})
                write_payload(conn, header[:-1] + b',"packets":[' + b','.join(self.pending) + b']}')
                while not acknowledged.wait(0.1):
                    if done.is_set() or self.worker.stop.is_set():
                        return
                self.sequence += len(self.pending)
                self.pending.clear()
                last_sent = monotonic()
                last_command_ack = command_ack
        except (OSError, ValueError):
            pass
        finally:
            with suppress(OSError):
                conn.shutdown(socket.SHUT_RDWR)

    def command(self, command, conn):
        sequence = command["sequence"]
        if sequence > self.worker.command_ack + 1:
            raise ValueError("Rathole Codex command sequence gap")
        if sequence > self.worker.command_ack:
            self.worker.work(command["packet"])
            self.worker.command_ack = sequence

    def serve(self, conn):
        conn.settimeout(15)
        conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        with conn.makefile("rb") as stream:
            hello = read_frame(stream)
            if not hmac.compare_digest(str(hello.get("key", "")), self.key):
                return
            if self.worker.stop.is_set():
                self.reset()
            write_frame(conn, {"client": self.client, "session": self.session, "runtimeToken": self.runtime_token})
            answer = read_frame(stream)
            if answer.get("reset"):
                self.reset()
                return
            session = answer["session"]
            if self.session is not None and session != self.session:
                self.reset()
                return
            self.session = session
            done, acknowledged = Event(), Event()
            sender = Thread(target=self.send_events, args=(conn, done, acknowledged), daemon=True)
            sender.start()
            try:
                while not self.worker.stop.is_set():
                    message = read_frame(stream)
                    if "command" in message:
                        self.command(message["command"], conn)
                    elif "ack" in message:
                        if message["ack"] != self.sequence + len(self.pending) - 1:
                            raise ValueError("Invalid rathole Codex acknowledgement")
                        acknowledged.set()
                    elif message != {"ping": True}:
                        raise ValueError("Invalid rathole Codex message")
            finally:
                done.set()
                with suppress(OSError):
                    conn.shutdown(socket.SHUT_RDWR)
                sender.join()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--key-file", type=Path)
    mode.add_argument("--report-url")
    mode.add_argument("--direct", action="store_true",
                      help="Use the runtime credential with no forwarding-rule report")
    parser.add_argument("--runtime-config", type=Path, required=True)
    parser.add_argument("--codex", type=Path, required=True)
    parser.add_argument("--codex-home", type=Path, default=Path.home() / ".codex")
    parser.add_argument("--execute-root", type=Path, action="append", required=True)
    parser.add_argument("--allow-full-access", action="store_true",
                        help="Allow explicitly requested unrestricted Codex execution")
    parser.add_argument("--upload-after-turn", nargs=2, metavar=("CLIENT", "CONFIG"))
    args = parser.parse_args()
    home = args.codex_home.resolve(strict=True)
    roots = [path.resolve(strict=True) for path in args.execute_root]
    if any(len(path.parts) < 3 or not path.is_dir() or path == Path.home()
           or path.is_relative_to(home) or home.is_relative_to(path) for path in roots):
        parser.error("Expected explicit workspace roots outside the Codex home")
    if args.runtime_config.stat().st_mode & 0o077:
        parser.error("Expected a private runtime config file")
    runtime_token = json.loads(args.runtime_config.read_text(encoding="utf-8"))["token"]
    if args.key_file:
        key = args.key_file.read_text(encoding="ascii").strip()
        if args.key_file.stat().st_mode & 0o077 or len(key) != 64 or any(c not in "0123456789abcdef" for c in key):
            parser.error("Expected a private 32-byte hex key file")
    else:
        if args.report_url:
            target = urlsplit(args.report_url)
            if (not target.hostname or target.username is not None or target.query or target.fragment
                    or not (target.scheme == "https" or target.scheme == "http" and target.hostname in {"127.0.0.1", "::1"})
                    or not target.path.endswith("/app-server-forward")):
                parser.error("Expected the Summer App Server forwarding API URL over HTTPS or loopback HTTP")
        key = hashlib.sha256(runtime_token.encode("ascii")).hexdigest()
    try:
        upload = TurnUpload(args.upload_after_turn, roots) if args.upload_after_turn else None
    except (ValueError, OSError, TypeError, KeyError):
        parser.error("Invalid post-turn upload configuration")
    bridge = Bridge(str(args.codex.resolve(strict=True)), home, roots, key, runtime_token,
                    allow_full_access=args.allow_full_access, upload=upload)
    stop = Event()
    try:
        with socket.create_server(("127.0.0.1", args.port)) as listener:
            print("Rathole Codex bridge listening on loopback", flush=True)
            if args.report_url:
                Thread(target=report_forward, args=(args.report_url, runtime_token, args.port, stop), daemon=True).start()
            while True:
                conn, _ = listener.accept()
                with conn:
                    try:
                        bridge.serve(conn)
                    except (EOFError, OSError, ValueError, KeyError, TypeError, AttributeError):
                        pass
    finally:
        stop.set()
        bridge.close()


if __name__ == "__main__":
    main()
