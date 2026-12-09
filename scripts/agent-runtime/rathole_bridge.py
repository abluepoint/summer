"""Loopback Codex bridge for a private rathole forwarding rule."""

import argparse
from contextlib import suppress
import hmac
import json
from pathlib import Path
from queue import Empty
import socket
import struct
from threading import Event, Thread
from time import monotonic
from uuid import uuid4

from execute import Worker

MAX_FRAME = 8 * 1024 * 1024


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


def write_frame(conn, message):
    data = json.dumps(message, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    if len(data) > MAX_FRAME:
        raise ValueError("Rathole Codex frame too large")
    conn.sendall(struct.pack("!I", len(data)) + data)


class Bridge:
    def __init__(self, executable, home, roots, key, runtime_token):
        self.executable = executable
        self.home = home
        self.roots = roots
        self.key = key
        self.runtime_token = runtime_token
        self.worker = None
        self.reset()

    def reset(self):
        if self.worker is not None:
            self.worker.stop.set()
            self.worker.close()
        self.worker = Worker(self.executable, self.home, self.roots, Event())
        self.client = str(uuid4())
        self.session = None
        self.sequence = 1
        self.pending = []

    def close(self):
        self.worker.stop.set()
        self.worker.close()

    def send_events(self, conn, done, acknowledged):
        last_sent = 0
        last_command_ack = -1
        try:
            while not done.is_set() and not self.worker.stop.is_set():
                if not self.pending:
                    try:
                        self.pending.append(self.worker.outbound.get(timeout=0.1))
                        while len(self.pending) < 3:
                            self.pending.append(self.worker.outbound.get_nowait())
                    except Empty:
                        pass
                command_ack = self.worker.command_ack
                if not self.pending and command_ack == last_command_ack and monotonic() - last_sent < 8:
                    continue
                acknowledged.clear()
                write_frame(conn, {"client": self.client, "session": self.session, "commandAck": command_ack,
                                   "firstSequence": self.sequence, "packets": self.pending})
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
    parser.add_argument("--key-file", type=Path, required=True)
    parser.add_argument("--runtime-config", type=Path, required=True)
    parser.add_argument("--codex", type=Path, required=True)
    parser.add_argument("--codex-home", type=Path, default=Path.home() / ".codex")
    parser.add_argument("--execute-root", type=Path, action="append", required=True)
    args = parser.parse_args()
    key = args.key_file.read_text(encoding="ascii").strip()
    if args.key_file.stat().st_mode & 0o077 or len(key) != 64 or any(c not in "0123456789abcdef" for c in key):
        parser.error("Expected a private 32-byte hex key file")
    home = args.codex_home.resolve(strict=True)
    roots = [path.resolve(strict=True) for path in args.execute_root]
    if any(len(path.parts) < 3 or not path.is_dir() or path == Path.home()
           or path.is_relative_to(home) or home.is_relative_to(path) for path in roots):
        parser.error("Expected explicit workspace roots outside the Codex home")
    if args.runtime_config.stat().st_mode & 0o077:
        parser.error("Expected a private runtime config file")
    runtime_token = json.loads(args.runtime_config.read_text(encoding="utf-8"))["token"]
    bridge = Bridge(str(args.codex.resolve(strict=True)), home, roots, key, runtime_token)
    try:
        with socket.create_server(("127.0.0.1", args.port)) as listener:
            print("Rathole Codex bridge listening on loopback", flush=True)
            while True:
                conn, _ = listener.accept()
                with conn:
                    try:
                        bridge.serve(conn)
                    except (EOFError, OSError, ValueError, KeyError, TypeError, AttributeError):
                        pass
    finally:
        bridge.close()


if __name__ == "__main__":
    main()
