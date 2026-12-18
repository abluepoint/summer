"""Exercise the actual Rust executable over the ProjectFiles wire protocol."""
import base64
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
from queue import Empty, Queue
import subprocess
import sys
import tempfile
import threading
import unittest
from uuid import uuid4

CLIENT = Path(os.environ.get("SUMMER_CLIENT", Path(__file__).resolve().parents[1] / "target/debug/summer-client"))

# Only the protocol fixture uses Python. The client cannot look up an interpreter.
ENV = dict(os.environ, PATH="/nonexistent")
MARKER = ".summer-project.json"
WORK = "X-Summer-File-Request"
TOKEN = "x" * 43


class Runtime(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_POST(self):
        fixture = self.server.fixture
        body = self.rfile.read(int(self.headers.get("Content-Length", "0")))
        if (self.headers.get("Authorization") != "Bearer " + TOKEN or
                self.path != f"/api/v1/public/runtime-connections/{fixture.runtime}/check-in"):
            return self.send_error(403)
        if self.headers.get("X-Summer-Project-Files") != "1":
            fixture.heartbeat = json.loads(body)
            self.send_response(410)
        elif self.headers.get(WORK):
            fixture.results.put((self.headers[WORK], self.headers["Content-Type"], json.loads(body)))
            self.send_response(204)
        else:
            try:
                key, command = fixture.requests.get(timeout=0.5)
            except Empty:
                self.send_response(204)
            else:
                self.send_response(200)
                self.send_header(WORK, key)
                self.send_header("Content-Type", "application/octet-stream")
                self.send_header("Content-Length", str(len(command)))
                self.end_headers()
                self.wfile.write(command)
                return
        self.end_headers()


class DynamicFilesTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.base = Path(scratch.name).resolve()
        self.root = self.base / "work" / "中文项目"
        self.root.mkdir(parents=True)
        self.runtime, self.source, self.saved = (str(uuid4()) for _ in range(3))
        self.config = self.base / "files.json"
        self.token = self.base / "runtime.json"
        self.token.write_text(json.dumps(dict(token=TOKEN)))
        self.token.chmod(0o600)
        self.requests, self.results = Queue(), Queue()
        server = ThreadingHTTPServer(("127.0.0.1", 0), Runtime)
        server.fixture = self
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        home = self.base / "codex"
        home.mkdir()
        self.catalog = home / "catalog"
        self.catalog.write_text(str(self.root))
        stub = self.base / "codex-fixture"
        stub.write_text(f"#!{sys.executable}\n" + """
import json,sys,os
from pathlib import Path
assert sys.argv[1:] == ['app-server','--listen','stdio://']
assert Path(os.environ['CODEX_HOME']) == Path.cwd()
def receive(method):
    req=json.loads(input())
    assert req['method']==method
    return req
req=receive('initialize')
print(json.dumps(dict(id=req['id'],result={})),flush=True)
receive('initialized')
while True:
    line=sys.stdin.readline()
    if not line: break
    req=json.loads(line)
    assert req['method']=='project/read'
    path=Path('catalog').read_text()
    print('{"method":"notification"}')
    row=dict(id=req['params']['projectId'],roots=[dict(path=path)])
    print(json.dumps(dict(id=req['id'],result=dict(project=row)) if path else
                     dict(id=req['id'],error={})),flush=True)
""")
        stub.chmod(0o700)
        self.policy = dict(enterprise="tenant", owner="alice", access="WRITE", home=str(home),
                           executable=str(stub), roots=[str(self.root.parent)])
        self.settings = dict(server=f"http://127.0.0.1:{server.server_port}", allowLoopbackHttp=True,
                             runtimeId=self.runtime, grants=[], tokenFile=str(self.token),
                             defaultFilePath=str(self.root), codexProjects=self.policy)
        self.hint = dict(id=self.source, directorySha256=self.digest(self.root), writable=True)
        self.command = dict(enterprise="tenant", runtime=self.runtime, project=self.saved,
                            actor="alice", args={"codex": self.hint}, path=[], operation="list")

    @staticmethod
    def digest(path):
        return hashlib.sha256(str(path).encode()).hexdigest()

    def save(self):
        self.config.write_text(json.dumps(self.settings))
        self.config.chmod(0o600)

    def start(self):
        self.save()
        child = subprocess.Popen([CLIENT, "files", self.config], env=ENV)
        self.addCleanup(child.wait, 5)
        self.addCleanup(child.terminate)

    def send(self, **changes):
        key = str(uuid4())
        self.requests.put((key, json.dumps({**self.command, **changes}).encode()))
        work, mime, result = self.results.get(timeout=7)
        self.assertEqual((key, "application/octet-stream"), (work, mime))
        self.assertEqual(self.heartbeat, {"localDirectory": str(self.root)})
        return result

    def test_dynamic_io_no_marker_and_no_overwrite(self):
        self.start()
        self.assertEqual(self.send(project=self.source), {"value": []})
        data = b"a" * 65535 + "项目".encode()
        upload = dict(operation="add", path=["a.txt"],
                      args=dict(codex=self.hint, content=base64.b64encode(data).decode()))
        self.assertEqual(self.send(**upload)["value"]["size"], len(data))
        self.assertEqual(self.send(**upload)["error"], "CONFLICT")
        preview = self.send(operation="preview", path=["a.txt"])["value"]
        self.assertTrue(preview["truncated"])
        self.assertEqual(preview["text"], "a" * 65535)
        for off in (0, 65536):
            chunk = self.send(operation="read", path=["a.txt"],
                              args=dict(codex=self.hint, offset=off, maxBytes=65536))["value"]
            self.assertEqual(base64.b64decode(chunk["content"]), data[off:off+65536])
            self.assertEqual(chunk["more"], off == 0)
        self.assertFalse((self.root / MARKER).exists())

    def test_unauthorized_and_out_of_scope(self):
        self.policy["access"] = "READ"
        self.start()
        for patch in (dict(actor="bob"), dict(enterprise="other"), dict(runtime=str(uuid4())),
                      dict(operation="create"), dict(operation="add"), dict(args={}),
                      dict(root=str(self.base)), dict(path=[".."]), dict(path=[".hidden"])):
            self.assertIn("error", self.send(**patch))
        self.assertEqual(self.send()["value"], [])
        for path in (self.root.parent / "moved", self.base / "work2", self.root / ".hidden"):
            path.mkdir()
            self.catalog.write_text(str(path))
            self.assertEqual(self.send()["error"], "ACCESS_DENIED")
            self.hint["directorySha256"] = self.digest(path)
            self.assertEqual("value" in self.send(), path.name == "moved")
        self.catalog.write_text("")
        self.assertEqual(self.send()["error"], "REFUSED")

    def test_hidden_files_and_links(self):
        outside = self.base / "outside.txt"
        outside.write_text("private")
        (self.root / "link").symlink_to(outside)
        (self.root / "dir").symlink_to(self.base)
        os.link(outside, self.root / "hard")
        (self.root / ".hidden").touch()
        (self.root / "target").mkdir()
        self.start()
        self.assertEqual([e["name"] for e in self.send()["value"]], ["target"])
        for path in (["link"], ["hard"], [".hidden"], ["dir", "outside.txt"], ["/tmp"]):
            self.assertIn("error", self.send(operation="preview", path=path))
        (self.root / MARKER).write_text(json.dumps(dict(runtime=self.runtime)))
        self.assertEqual(self.send()["error"], "REFUSED")

    def test_explicit_binding_and_denial_precedence(self):
        self.settings["grants"] = [dict(enterprise="tenant", project=self.saved, root=str(self.root),
                                        readers=["reader"], writers=["writer"])]
        self.start()
        self.assertEqual(self.send()["error"], "ACCESS_DENIED")
        self.assertEqual(self.send(project=self.source)["error"], "ACCESS_DENIED")
        self.assertEqual(self.send(operation="create", actor="writer", args={"name":"demo"})["value"]["name"], "demo")
        self.assertEqual(self.send(operation="open", actor="reader")["value"]["name"], "demo")
        self.assertEqual(self.send(operation="add", actor="reader")["error"], "ACCESS_DENIED")
        self.assertEqual(self.send(actor="reader")["value"], [])

    def test_bind_and_serve_without_codex_or_python(self):
        del self.settings["codexProjects"]
        self.settings["grants"] = [dict(enterprise="tenant", project=self.saved, root=str(self.root),
                                        readers=["alice"])]
        self.token.write_text(TOKEN)
        self.save()
        command = [CLIENT, "bind", self.config, self.saved]
        subprocess.run(command, env=ENV, check=True)
        marker = self.root / MARKER
        original = marker.read_bytes()
        self.assertEqual(json.loads(original), dict(enterprise="tenant", runtime=self.runtime,
                                                   project=self.saved, name=self.saved))
        subprocess.run(command, env=ENV, check=True)
        self.settings["runtimeId"] = str(uuid4())
        self.save()
        self.assertNotEqual(subprocess.run(command, env=ENV, capture_output=True).returncode, 0)
        self.assertEqual(marker.read_bytes(), original)
        self.settings["runtimeId"] = self.runtime
        self.start()
        self.assertEqual(self.send(args={}), {"value": []})
        self.assertEqual(self.send(operation="add")["error"], "ACCESS_DENIED")

    def test_refuse_invalid_credentials_and_overlapping_grants(self):
        self.save()
        self.token.write_text("z" * 43)
        command = [CLIENT, "files", self.config]
        result = subprocess.run(command, env=ENV, capture_output=True, timeout=5)
        self.assertNotEqual(result.returncode, 0)
        self.assertNotIn(b"z" * 43, result.stderr)
        self.assertIn("凭据", result.stderr.decode())
        self.settings["grants"] = [dict(enterprise="tenant", project=str(uuid4()), root=str(root))
                                   for root in (self.root, self.root.parent)]
        self.save()
        result = subprocess.run(command, env=ENV, capture_output=True, timeout=5)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("重叠", result.stderr.decode())

    def test_private_config_and_removed_command(self):
        self.save()
        self.assertNotIn("  agent ", subprocess.check_output([CLIENT, "--help"], text=True, env=ENV))
        self.assertEqual(subprocess.run([CLIENT, "agent"], env=ENV, capture_output=True).returncode, 2)
        self.policy["roots"] = [str(self.base)]
        self.save()
        result = subprocess.run([CLIENT, "files", self.config], env=ENV, capture_output=True, timeout=4)
        self.assertNotEqual(result.returncode, 0)
        self.assertNotIn(TOKEN.encode(), result.stderr)


if __name__ == "__main__":
    unittest.main()
