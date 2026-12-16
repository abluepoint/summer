"""Exercise the built client with disposable project files and a loopback protocol fixture."""
import hashlib
import base64
import json
import os
from pathlib import Path
import subprocess
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit, urlencode
from uuid import uuid4

CLIENT = Path(os.environ.get("SUMMER_CLIENT", Path(__file__).resolve().parents[1] / "target/debug/summer-client"))
CHUNK = 2 * 1024 * 1024


class Server(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def reply(self, status=200, data=None, **headers):
        body = json.dumps({"code": 10000, "data": data}).encode() if status == 200 else b""
        self.send_response(status)
        self.send_header("Content-Length", str(len(body)))
        for name, value in headers.items():
            self.send_header(name, str(value))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        test = self.server.test
        url = urlsplit(self.path)
        if url.path == "/oauth2/authorize":
            params = parse_qs(url.query)
            redirect = urlsplit(params["redirect_uri"][0])
            if (params["client_id"] != ["summer-desktop"] or params["code_challenge_method"] != ["S256"]
                    or redirect.hostname != "127.0.0.1" or redirect.path != "/oauth2/callback"):
                return self.reply(400)
            test.pkce = params["code_challenge"][0]
            test.scope = params["scope"][0]
            self.send_response(302)
            self.send_header("Location", redirect.geturl() + "?" + urlencode(
                {"state": params["state"][0], "code": "test-code"}))
            self.end_headers()
            return
        if url.path == "/favicon.ico":
            return self.reply(204)
        if test.expire_once and url.path.endswith("/mapping"):
            test.expire_once = False
            return self.reply(401)
        if self.headers.get("Authorization") != "Bearer " + test.token:
            self.reply(403)
        elif url.path.endswith("/mapping"):
            self.reply(data=test.mapping)
        elif url.path.endswith("/entries"):
            if test.exchanges and test.upload:
                self.reply(data=[dict(name="fixture.txt", size=len(test.upload), folder=False)])
            else:
                self.reply(data=[])
        elif url.path.endswith("/download") and parse_qs(url.query).get("digestOnly") == ["true"]:
            self.reply(204, **{"X-Summer-SHA256": hashlib.sha256(test.upload).hexdigest()})
        else:
            self.reply(404)

    def do_POST(self):
        test = self.server.test
        if self.path in ("/oauth2/token", "/oauth2/revoke"):
            form = parse_qs(self.rfile.read(int(self.headers["Content-Length"])).decode())
            if form["client_id"] != ["summer-desktop"] or "client_secret" in form:
                return self.reply(400)
            if self.path.endswith("/revoke"):
                if form.get("token") != [test.refresh]:
                    return self.reply(400)
                test.revoked = True
                return self.reply()
            if form["grant_type"] == ["authorization_code"]:
                challenge = base64.urlsafe_b64encode(hashlib.sha256(form["code_verifier"][0].encode()).digest())
                if challenge.decode().rstrip("=") != test.pkce or form["code"] != ["test-code"]:
                    return self.reply(400)
            elif form.get("refresh_token") != [test.refresh]:
                return self.reply(400)
            test.exchanges += 1
            test.token = str(uuid4())
            test.refresh = str(uuid4())
            body = json.dumps(dict(access_token=test.token, refresh_token=test.refresh, scope=test.scope,
                                   token_type="Bearer", expires_in=20 if test.exchanges == 1 else 900)).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if self.path.endswith("/check-in"):
            if not self.headers.get("X-Summer-Project-Files"):
                test.heartbeats += 1
                self.reply(410)
            else:
                test.claim.set()
                self.reply(204)
            return
        params = parse_qs(urlsplit(self.path).query)
        raw = self.rfile.read(int(self.headers["Content-Length"]))
        part = raw.split(b"\r\n\r\n", 1)[1].rsplit(b"\r\n--", 1)[0]
        start = int(params.get("offset", [-1])[0])
        test.requests.append((params["uploadId"][0], start, len(part)))
        if start == CHUNK and not test.dropped:
            test.dropped = True
            self.reply(503)
            return
        if start == len(test.upload):
            test.upload.extend(part)
        self.reply(data={"uploaded": len(test.upload) == test.size}, **{"Upload-Offset": len(test.upload)})


class ClientTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.state = Path(tmp.name).resolve()
        self.root = self.state / "src"
        self.root.mkdir()
        self.token = "x" * 43
        self.path = self.state / "config.json"
        self.token_path = self.state / "key"
        self.token_path.write_text(self.token)
        self.token_path.chmod(0o600)
        self.requests = []
        self.heartbeats = 0
        self.claim = threading.Event()
        self.upload = bytearray()
        self.size = CHUNK + 37
        self.dropped = False
        self.expire_once = False
        self.exchanges = 0
        self.revoked = False
        server = ThreadingHTTPServer(("127.0.0.1", 0), Server)
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        server.test = self
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.origin = f"http://127.0.0.1:{server.server_port}"
        self.mapping = dict(id=str(uuid4()), runtimeId=str(uuid4()), localDirectory=str(self.root),
                            repositoryId=str(uuid4()), repositoryDirectory="fixture")
        cfg = dict(**self.mapping, server=self.origin, enterpriseId="tenant", tokenFile=str(self.token_path), mode="upload")
        cfg["projectId"] = cfg.pop("id")
        self.save(cfg)

    def save(self, config):
        self.path.write_text(json.dumps(config))
        self.path.chmod(0o600)

    def invoke(self, action, *args, success=True):
        result = subprocess.run([CLIENT, action, self.path, *args], capture_output=True, timeout=20)
        self.assertNotIn(self.token.encode(), result.stdout + result.stderr)
        self.assertEqual(result.returncode == 0, success, result.stderr)
        return result.stdout

    @unittest.skipUnless(os.environ.get("SUMMER_TEST_BROWSER") == "1", "opens the system browser")
    def test_system_browser_login_refresh_sync_and_logout(self):
        config = json.loads(self.path.read_text())
        del config["tokenFile"]
        self.save(config)
        self.invoke("login")
        try:
            self.assertEqual(self.exchanges, 1)
            file = b"sample for browser sync"
            (self.root / "fixture.txt").write_bytes(file)
            self.size = len(file)
            self.invoke("sync")
            self.assertEqual(self.upload, file)
            self.assertEqual(self.exchanges, 2)  # renewed before first transfer
            self.expire_once = True
            self.invoke("plan")
            self.assertEqual(self.exchanges, 3)  # one bounded retry after a read-only 401
            self.invoke("plan")
            self.assertEqual(self.exchanges, 3)
            self.assertNotIn(self.refresh, self.path.read_text())
        finally:
            self.invoke("logout")
        self.assertTrue(self.revoked)
        self.invoke("plan", success=False)

    def test_resume_only_unconfirmed_range(self):
        source = b"a" * self.size
        (self.root / "demo.txt").write_bytes(source)
        self.invoke("plan")
        self.assertEqual(self.requests, [])
        self.invoke("sync", success=False)
        self.assertEqual(len(self.upload), CHUNK)
        self.invoke("sync")
        self.assertEqual(self.upload, source)
        self.assertEqual(len({r[0] for r in self.requests}), 1)
        self.assertEqual([r[1] for r in self.requests], [-1, 0, CHUNK, -1, CHUNK])

    def test_no_transfer_when_binding_or_permissions_change(self):
        (self.root / "file").write_text("hello")
        self.mapping["repositoryDirectory"] = "other"
        self.invoke("sync", success=False)
        self.mapping["repositoryDirectory"] = "fixture"
        self.token_path.chmod(0o644)
        self.invoke("sync", success=False)
        self.assertFalse(self.requests)

    def test_file_only_agent_claims_after_rathole_heartbeat(self):
        project = self.mapping["id"]
        grant = dict(enterprise="tenant", project=project, root=str(self.root), readers=["reader"])
        self.save(dict(server=self.origin, allowLoopbackHttp=True, tokenFile=str(self.token_path),
                       runtimeId=self.mapping["runtimeId"], grants=[grant]))
        self.invoke("bind", project)
        self.invoke("bind", project)
        grant["project"] = str(uuid4())
        self.invoke("bind", grant["project"], success=False)
        with subprocess.Popen([CLIENT, "files", self.path]) as worker:
            try:
                self.assertTrue(self.claim.wait(5))
                self.assertEqual(self.heartbeats, 1)
            finally:
                worker.terminate()
                worker.wait(timeout=4)


if __name__ == "__main__":
    unittest.main()
