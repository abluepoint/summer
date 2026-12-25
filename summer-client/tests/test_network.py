"""Native network manager, offline recovery and HTTPS/SSE contracts."""
import hashlib
from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import shutil
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from uuid import uuid4

from test_runtime import CLIENT, ENV, private, port, stop, connect


class NetworkTest(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root=Path(tmp.name).resolve()
        self.engine=self.root/"engine"
        self.engine.write_text(f"#!{sys.executable}\n"+"""
import os,sys,time
from pathlib import Path
assert "RATHOLE_MANAGEMENT_PASSWORD" not in os.environ
cfg=Path(sys.argv[-1])
assert not cfg.stat().st_mode & 0o077
Path(__file__).with_suffix('.result').write_text(sys.argv[1]+':'+cfg.read_text())
time.sleep(100)
""")
        self.engine.chmod(0o700)

    def test_managed_server_and_client(self):
        for role in ('server','client'):
            with self.subTest(role=role):
                n=port()
                result=self.root/'engine.result'
                password=str(uuid4())
                token=role[0]+'_'+hashlib.sha256(f'summer-rathole-management-password:{role}:{password}'.encode()).hexdigest()
                def put(code,revision=2,authorized=True,state="READY",split_body=False):
                    conn=HTTPConnection("127.0.0.1",n,timeout=5)
                    try:
                        data=json.dumps(dict(revision=revision,mode=role,state=state,toml="configuration")).encode()
                        conn.putrequest("PUT", "/v1/config")
                        conn.putheader("Authorization", "Bearer " + (token if authorized else "wrong"))
                        conn.putheader("Content-Type", "application/json")
                        conn.putheader("Content-Length", str(len(data)))
                        conn.endheaders()
                        if split_body:
                            # Let the nonblocking listener accept before sending the body.
                            time.sleep(0.3)
                        conn.send(data)
                        self.assertEqual(conn.getresponse().status,code)
                    finally:conn.close()
                profile=private(self.root/f"{role}.json",dict(name=role,args=["--mode",role,"--manage-listen",f"127.0.0.1:{n}",
                                   "--rathole",str(self.engine),"--cache",str(self.root/f"{role}.cache")]))
                for initial in (True,False):
                    proc=subprocess.Popen([CLIENT,"network","--profile",profile],env=dict(ENV,RATHOLE_MANAGEMENT_PASSWORD=password))
                    try:
                        connect(n).close()
                        if initial:
                            put(401,authorized=False)
                            put(204, split_body=True)
                            put(204)
                            put(409,revision=1)
                            put(409,state="DISABLED")
                        for _ in range(40):
                            if result.is_file():break
                            time.sleep(.05)
                        self.assertEqual(result.read_text(),f"--{role}:configuration")
                        result.unlink()
                        if not initial:put(204,revision=3,state="DISABLED")
                    finally:stop(proc)

    def certificates(self):
        cert,key=self.root/"cert",self.root/"key"
        cfg=self.root/"openssl.cfg"
        cfg.write_text("[req]\ndistinguished_name=dn\nx509_extensions=server\n[dn]\n[server]\nsubjectAltName=IP:127.0.0.1\nbasicConstraints=CA:FALSE\n")
        ca=self.root/"ca"
        ca_key=self.root/"ca-key"
        def openssl(*a):
            subprocess.run(["openssl",*a],check=True,capture_output=True)
        openssl("req","-x509","-newkey","rsa:2048","-nodes","-days","1","-subj","/CN=TestCA","-keyout",ca_key,"-out",ca)
        openssl("req","-new","-newkey","rsa:2048","-nodes","-subj","/CN=localhost","-keyout",key,"-out",self.root/"csr")
        openssl("x509","-req","-in",self.root/"csr","-CA",ca,"-CAkey",ca_key,"-CAcreateserial","-days","1",
                "-out",cert,"-extfile",cfg,"-extensions","server")
        return cert, key, ca

    @unittest.skipUnless(shutil.which("openssl"), "fixture certificate")
    def test_active_peer_requires_approval_and_matching_rules(self):
        cert, key, ca = self.certificates()
        pair, proof, token = str(uuid4()), "p_" + "1" * 64, "9" * 64
        requests = []
        response = {"state": "PENDING"}

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args): pass

            def do_POST(self):
                if (self.path != "/api/v1/public/rathole-pairing/" + pair or
                        self.headers.get("Authorization") != "Bearer " + proof):
                    self.send_error(401)
                    return
                requests.append(json.loads(self.rfile.read(int(self.headers["Content-Length"]))))
                data = json.dumps(dict(code=10000, data=response)).encode()
                self.send_response(200)
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.addCleanup(server.server_close)
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(cert, key)
        server.socket = ctx.wrap_socket(server.socket, server_side=True)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.shutdown)
        url = f"wss://127.0.0.1:{server.server_port}/message"
        key_file = self.root / "app.p2p"
        key_file.write_text("p2p-v1:" + "3" * 64)
        key_file.chmod(0o600)
        peer = dict(remoteUrl=url, purpose="preview", rules=[
            dict(name="demo", protocol="tcp", port="8091"),
            dict(name="secure", protocol="tcp", port="8092",
                 p2p=dict(mode="auto", keyFile=str(key_file)))])
        identity = private(self.root/"peer.secret", dict(id=pair, name="mac", proof=proof, peer=peer))
        profile = private(self.root/"mac.json", dict(name="mac", args=[
            "--peer-file", str(identity), "--rathole", str(self.engine)]))
        child = subprocess.Popen([CLIENT, "network", "--profile", profile], env=dict(ENV, SSL_CERT_FILE=str(ca)))
        self.addCleanup(stop, child)
        status = profile.with_suffix(".status")
        result = self.engine.with_suffix(".result")

        def wait_for(state):
            for _ in range(90):
                if status.exists():
                    text = status.read_text()
                    self.assertNotIn(proof, text)
                    self.assertNotIn(token, text)
                    if json.loads(text)["state"] == state:
                        return json.loads(text)
                self.assertIsNone(child.poll())
                time.sleep(.1)
            self.fail(f"Missing {state}, got {status.read_text() if status.exists() else 'no status'}")

        wait_for("等待审批")
        self.assertFalse(result.exists())
        response.update(state="APPROVED", token=token, rules=[dict(name="other", protocol="tcp")])
        wait_for("等待转发规则")
        self.assertFalse(result.exists())
        response["rules"] = [dict(name="demo", protocol="tcp")]
        self.assertEqual(wait_for("转发运行中")["activeRules"], ["demo"])
        for _ in range(30):
            if result.exists(): break
            time.sleep(.1)
        self.assertIn("127.0.0.1:8091", result.read_text())
        self.assertNotIn("8092", result.read_text())
        self.assertNotIn("p2p", result.read_text())
        result.unlink()
        response["rules"].append(dict(name="secure", protocol="tcp"))
        for _ in range(80):
            if result.exists() and "8092" in result.read_text():
                break
            time.sleep(.1)
        self.assertTrue(result.exists())
        self.assertIn("8092", result.read_text())
        self.assertIn("provider", result.read_text())
        self.assertEqual(wait_for("转发运行中")["activeRules"], ["demo", "secure"])
        self.assertNotIn("3" * 64, status.read_text())
        response.clear()
        response.update(state="REVOKED")
        self.assertEqual(wait_for("已撤销")["activeRules"], [])
        self.assertTrue(all(body == dict(name="mac", purpose="preview", remoteUrl=url,
                                         action="SYNC", includeRules=True) for body in requests))

    @unittest.skipUnless(shutil.which("openssl"),"fixture certificate")
    def test_https_report_sse_command_and_event(self):
        cert, key, ca = self.certificates()
        received=threading.Event()
        session,channel=str(uuid4()),str(uuid4())
        class Handler(BaseHTTPRequestHandler):
            def log_message(self,*args):pass
            def do_POST(self):
                data=self.rfile.read(int(self.headers.get('Content-Length',0)))
                if self.path.endswith('/check-in'):
                    self.send_response(204);self.end_headers();return
                batch=json.loads(data)
                if batch["session"]==session and batch["commandAck"]==2 and batch["packets"]:
                    packet=batch["packets"][0]
                    if packet["channel"]==channel and packet["frame"]==dict(id=1,result=dict(ids=[])):
                        received.set()
                ack=str(batch["firstSequence"]+len(batch["packets"])-1).encode()
                self.send_response(200)
                self.send_header("Content-Length",str(len(ack)))
                self.end_headers()
                self.wfile.write(ack)
            def do_GET(self):
                self.send_response(200)
                self.send_header("Content-Type","text/event-stream")
                self.send_header("X-Codex-Session",session)
                self.end_headers()
                for seq,p in enumerate([dict(kind="open"),dict(kind="frame",frame=dict(id=1,method="summer/activeThreads",params={}))],1):
                    self.wfile.write(f'id: {seq}\ndata: {json.dumps(dict(channel=channel,**p))}\n\n'.encode())
                self.wfile.flush()
                received.wait(10)
        server=ThreadingHTTPServer(("127.0.0.1",0),Handler)
        self.addCleanup(server.server_close)
        ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(cert,key)
        server.socket=ctx.wrap_socket(server.socket,server_side=True)
        threading.Thread(target=server.serve_forever,daemon=True).start()
        self.addCleanup(server.shutdown)
        cfg=private(self.root/"runtime.json",dict(url=f"https://127.0.0.1:{server.server_port}/api/v1/public/runtime-connections/{uuid4()}/check-in",token="a"*43))
        self.engine.write_text(f"#!{sys.executable}\nimport json,sys\nfor line in sys.stdin:\n v=json.loads(line)\n if 'id' in v:print(json.dumps(dict(id=v['id'],result={{}})),flush=True)\n")
        for d in ('work','home'):(self.root/d).mkdir()
        proc=subprocess.Popen([CLIENT,"runtime","report","--sse","--watch","--ca-file",ca,"--codex",self.engine,
                               "--codex-home",self.root/'home',"--execute-root",self.root/'work',"--config",cfg],env=ENV)
        self.addCleanup(stop,proc)
        self.assertTrue(received.wait(12),proc.poll())
