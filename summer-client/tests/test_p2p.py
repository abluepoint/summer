"""Two real Summer supervisors, a WebSocket rathole relay and TCP targets."""
import json
import os
from pathlib import Path
import secrets
import select
import socket
import socketserver
import struct
import subprocess
import tempfile
import threading
import time
import unittest
from uuid import uuid4

from test_runtime import CLIENT, ENV, connect, port, private, stop

ENGINE = Path(os.environ.get("SUMMER_RATHOLE_BINARY",
    Path(__file__).resolve().parents[3] / "rathole/target/debug/rathole"))


class Echo(socketserver.BaseRequestHandler):
    def handle(self):
        self.server.calls += 1
        while True:
            data = self.request.recv(65536)
            if not data:
                break
            self.request.sendall(data)


class Meter(socketserver.BaseRequestHandler):
    """Count bytes on the visitor-facing TCP connection, independently of engine logs."""
    def handle(self):
        with socket.create_connection(("127.0.0.1", self.server.relay), timeout=10) as upstream:
            sockets = [self.request, upstream]
            while True:
                readable, _, _ = select.select(sockets, [], [], 10)
                if not readable:
                    return
                for source in readable:
                    try:
                        block = source.recv(65536)
                        if not block:
                            return
                        self.server.seen.extend(block)
                        (self.request if source is upstream else upstream).sendall(block)
                    except (ConnectionResetError, BrokenPipeError):
                        return


class Stun(socketserver.BaseRequestHandler):
    def handle(self):
        request, udp = self.request
        if request[:2] != b'\x00\x01':
            return
        self.server.calls += 1
        mapped = self.client_address[1] if self.server.reachable else self.server.unused
        value = struct.pack("!HHHHI", 0x20, 8, 1, mapped ^ 0x2112, 0x7f000001 ^ 0x2112a442)
        udp.sendto(struct.pack("!HH", 0x101, len(value)) + request[4:20] + value, self.client_address)


@unittest.skipUnless(ENGINE.is_file(), "build the adjacent rathole with P2P first")
class P2P(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name).resolve()
        self.env = dict(ENV, HOME=str(self.home))
        self.folder = self.home / "Library/Application Support/abluepoint/summer-client/network"
        self.folder.mkdir(mode=0o700, parents=True)
        self.folder.parent.chmod(0o700)
        self.log = self.home / "engine.log"
        self.key = self.home / "private.p2p"
        self.secret = secrets.token_hex(32)
        self.key.write_text("p2p-v1:" + self.secret)
        self.key.chmod(0o600)
        self.echo = self.serve(socketserver.ThreadingTCPServer, Echo)
        self.stun = self.serve(socketserver.UDPServer, Stun)
        self.stun.reachable = True
        sink = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.addCleanup(sink.close)
        sink.bind(("127.0.0.1", 0))
        self.stun.unused = sink.getsockname()[1]
        self.visit, self.relay, self.ordinary, self.control = port(), port(), port(), port()
        self.meter = self.serve(socketserver.ThreadingTCPServer, Meter)
        self.meter.relay = self.relay
        self.meter.seen = bytearray()

    def serve(self, kind, handler):
        server = kind(("127.0.0.1", 0), handler)
        server.calls = 0
        server.daemon_threads = True
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        threading.Thread(target=server.serve_forever, args=(0.05,), daemon=True).start()
        return server

    def manage(self, action, ok=True, **params):
        response = subprocess.run([CLIENT, "manage"], text=True, capture_output=True,
            env=self.env, input=json.dumps(dict(action=action, version=1, **params)), check=True)
        self.assertNotIn(self.secret, response.stdout + response.stderr)
        result = json.loads(response.stdout)
        self.assertEqual(result["ok"], ok, result.get("error"))
        return result

    def start(self, *args):
        with self.log.open("ab") as out:
            proc = subprocess.Popen(args, env=self.env, stdout=out, stderr=out)
        self.addCleanup(lambda: stop(proc) if proc.poll() is None else None)
        return proc

    def launch(self, file):
        profile = json.loads(file.read_text())
        if ENGINE != CLIENT.with_name("rathole"):
            profile["args"] += ["--rathole", str(ENGINE)]
            private(file, profile)
        return self.start(CLIENT, "network", "--profile", file)

    def setup_pair(self, mode="auto", wrong=False, stun=True):
        pair = "connection_" + uuid4().hex
        token = secrets.token_hex(32)
        transport = 'type="websocket"\n'
        server = self.home / "relay.toml"
        server.write_text(f'[server]\nbind_addr="127.0.0.1:{self.control}"\n'
            f'[server.transport]\n{transport}[server.transport.websocket]\ntls=false\n')
        client = (f'[client]\nremote_addr="127.0.0.1:{self.control}"\n'
            f'[client.transport]\n{transport}[client.transport.websocket]\ntls=false\n')
        for name, number in [("app", self.relay), ("ordinary", self.ordinary)]:
            key = pair + "_" + name + "_tcp"
            with server.open("a") as f:
                f.write(f'[server.services.{key}]\nbind_addr="127.0.0.1:{number}"\ntoken="{token}"\n')
            client += (f'[client.services.{key}]\nlocal_addr="127.0.0.1:{self.echo.server_address[1]}"\n'
                       f'type="tcp"\ntoken="{token}"\n')
        self.server = self.start(os.environ.get("SUMMER_RELAY_BINARY", ENGINE), "--server", server)
        password = self.home / "passwd"
        password.write_text(secrets.token_hex(32))
        password.chmod(0o600)
        cache = private(self.folder / "edge.cache", dict(revision=7,
            desired=dict(mode="client", state="READY", toml=client)))
        original = cache.read_bytes()
        edge = private(self.folder / "edge.json", dict(name="edge", args=["--mode", "client",
            "--manage-listen", f"127.0.0.1:{port()}", "--cache", str(cache), "--password-file", str(password)]))
        opts = dict(keyFile=str(self.key), mode=mode,
                    stunServer=f"127.0.0.1:{self.stun.server_address[1]}" if stun else "")
        row = self.manage("list")["rows"][0]
        local = row["offeredRules"]
        next(rule for rule in local["rules"] if rule["name"] == "app")["p2p"] = opts
        self.manage("save", config=dict(row["config"], localRules=local), confirmed=True)
        self.assertEqual(original, cache.read_bytes())
        if wrong:
            other = self.home / "other.p2p"
            other.write_text("p2p-v1:" + secrets.token_hex(32))
            other.chmod(0o600)
            opts = dict(opts, keyFile=str(other))
        visitor = dict(kind="network", name="visit", role="client", mode="visitor", listen="127.0.0.1",
            address=f"127.0.0.1:{self.meter.server_address[1]}", port=str(self.visit), cache=False, p2p=opts)
        self.manage("save", config=visitor, confirmed=True)
        saved = next(r["config"] for r in self.manage("list")["rows"] if r["config"]["name"] == "visit")
        self.assertEqual(saved["p2p"], opts)
        self.visitor = self.folder / (saved["id"] + ".json")
        self.provider = self.launch(edge)
        self.roundtrip(self.ordinary, b"unchanged relay")
        self.process = self.launch(self.visitor)
        self.assertEqual(original, cache.read_bytes())

    def roundtrip(self, number, data):
        with connect(number) as sock:
            sock.sendall(data)
            received = bytearray()
            while len(received) < len(data):
                chunk = sock.recv(65536)
                self.assertTrue(chunk, "unexpected EOF")
                received.extend(chunk)
            self.assertEqual(received, data)

    def route(self, expected):
        for _ in range(50):
            path = self.visitor.with_suffix(".status")
            if path.exists() and expected in json.loads(path.read_text())["state"]:
                break
            time.sleep(.05)
        else:
            self.fail("route did not match " + expected)
        self.assertNotIn(self.secret, self.log.read_text())

    def test_pair_direct_ik_fallback_and_recovery(self):
        self.setup_pair()
        self.roundtrip(self.visit, os.urandom(180000))
        self.route("P2P 直连")
        direct_size = len(self.meter.seen)
        self.assertGreater(direct_size, 0)
        self.assertLess(direct_size, 4096)
        pins = list(self.folder.rglob("client-server-pin.toml"))
        self.assertEqual(len(pins), 2)
        saved = {p: p.read_bytes() for p in pins}
        self.stun.reachable = False
        payload = os.urandom(80000)
        self.roundtrip(self.visit, payload)
        self.route("加密中继")
        relayed = len(self.meter.seen) - direct_size
        self.assertGreater(relayed, 2 * len(payload))
        self.assertNotIn(payload[:32], self.meter.seen)
        print(f"TCP relay bytes: direct={direct_size}, fallback={relayed}")
        self.stun.reachable = True
        stop(self.process)
        self.process = self.start(CLIENT, "network", "--profile", self.visitor)
        self.roundtrip(self.visit, b"direct again")
        self.route("P2P 直连")
        self.assertGreaterEqual(self.stun.calls, 6)
        self.assertEqual(self.echo.calls, 4)
        self.assertEqual(saved, {p: p.read_bytes() for p in pins})

    def test_lan_without_external_stun(self):
        self.setup_pair(mode="direct", stun=False)
        self.roundtrip(self.visit, b"local")
        self.route("P2P 直连")
        self.assertEqual(self.stun.calls, 0)

    def test_forced_encrypted_relay(self):
        self.setup_pair(mode="relay")
        self.roundtrip(self.visit, b"encrypted relay")
        self.route("加密中继")
        self.assertEqual(self.stun.calls, 0)

    def assert_rejected(self):
        before = self.echo.calls
        with connect(self.visit) as conn:
            try:
                conn.sendall(b"do not deliver")
                self.assertEqual(conn.recv(1), b"")
            except ConnectionResetError:
                pass
        self.route("失败")
        self.assertEqual(self.echo.calls, before)

    def test_direct_session_closes_when_approved_control_channel_ends(self):
        self.setup_pair(mode="direct", stun=False)
        with connect(self.visit) as sock:
            sock.sendall(b"live")
            self.assertEqual(sock.recv(4, socket.MSG_WAITALL), b"live")
            self.route("P2P 直连")
            stop(self.server)
            try:
                self.assertEqual(sock.recv(1), b"")
            except ConnectionResetError:
                pass

    def test_direct_only_rejects_unreachable(self):
        self.stun.reachable = False
        self.setup_pair(mode="direct")
        self.assert_rejected()

    def test_wrong_key_does_not_fall_back(self):
        self.setup_pair(wrong=True)
        self.assert_rejected()
        self.assertFalse(list(self.folder.rglob("client-server-pin.toml")))
        self.assertEqual(self.stun.calls, 0)


    def test_pinned_visitor_cannot_be_replaced_by_key_holder(self):
        self.setup_pair()
        self.roundtrip(self.visit, b"first")
        self.route("P2P 直连")
        stop(self.process)
        self.visitor.with_suffix(".p2p").rename(self.home / "saved-state")
        self.process = self.start(CLIENT, "network", "--profile", self.visitor)
        self.assert_rejected()

    def test_unpaired_input_is_never_delivered(self):
        self.setup_pair()
        with connect(self.relay) as conn:
            conn.sendall(b"GET / HTTP/1.0\r\n\r\n")
            try:
                self.assertEqual(conn.recv(1), b"")
            except ConnectionResetError:
                pass
        self.assertEqual(self.echo.calls, 1)
        self.roundtrip(self.visit, b"still works")

    def test_visitor_rejects_nonlocal_listener_and_insecure_key(self):
        visitor = dict(kind="network", name="visit", role="client", mode="visitor", listen="0.0.0.0",
            address="127.0.0.1:5001", port=str(self.visit), cache=False,
            p2p=dict(keyFile=str(self.key), mode="auto"))
        self.manage("validate", ok=False, config=visitor)
        self.key.chmod(0o644)
        visitor["listen"] = "127.0.0.1"
        self.manage("validate", ok=False, config=visitor)
