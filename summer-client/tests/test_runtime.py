"""Black-box contract tests. Only the harness and fake Codex use Python."""
import base64
import hashlib
import http.client
import json
import os
from pathlib import Path
import secrets
import socket
import sqlite3
import struct
import subprocess
import sys
import tempfile
import time
import unittest
from uuid import uuid4

CLIENT = Path(os.environ.get("SUMMER_CLIENT",Path(__file__).resolve().parents[1]/"target/debug/summer-client"))
ENV = dict(os.environ, PATH="/nonexistent")
THREAD = str(uuid4())


def private(path, value):
    path.write_text(json.dumps(value))
    path.chmod(0o600)
    return path


def port():
    with socket.socket() as server:
        server.bind(("127.0.0.1",0))
        return server.getsockname()[1]


def connect(number):
    for _ in range(70):
        try:
            return socket.create_connection(("127.0.0.1",number),timeout=10)
        except ConnectionRefusedError:
            time.sleep(.1)
    raise TimeoutError("listener")


def stop(child):
    child.terminate()
    child.wait(timeout=8)


def send(s,value):
    raw=json.dumps(value).encode()
    s.sendall(struct.pack("!I",len(raw))+raw)


def read(s):
    def take(n):
        b=bytearray()
        while len(b)<n:
            chunk=s.recv(n-len(b))
            if not chunk: raise EOFError()
            b.extend(chunk)
        return b
    return json.loads(take(struct.unpack("!I",take(4))[0]))


class Runtime(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root=Path(tmp.name).resolve()
        self.project=self.root/"demo"
        self.project.mkdir()
        self.home=self.root/"codex"
        self.home.mkdir()
        self.fake=self.root/"app-server"
        self.fake.write_text(f"#!{sys.executable}\nimport sys,json,pathlib,os\nthread={THREAD!r}\n"+"""
from pathlib import Path
assert sys.argv[1:]==['app-server','--listen','stdio://']
for line in sys.stdin:
    frame=json.loads(line)
    name=frame.get('method')
    p=frame.get('params') or {}
    with Path('calls').open('a') as log: print(name,file=log)
    if 'id' not in frame: continue
    result={}
    if name in ('thread/start','thread/read','thread/resume'):
        result={'thread':{'id':thread,'cwd':os.getcwd()},'readState':{'revision':'rev1'}}
    elif name=='thread/list':
        result={'data':[{'id':thread,'cwd':os.getcwd()},{'id':'other','cwd':'/'}],
                'readStates':{thread:{},'other':{}}}
    elif name=='project/list':
        catalog=Path(os.environ['CODEX_HOME'])/'projects.json'
        result=json.loads(catalog.read_text()) if catalog.exists() else {'data':[{'id':'one','name':'demo','roots':[{'path':os.getcwd()},{'path':'/'}]}]}
    elif name=='turn/start':
        if len(p['input'])>1:
            assert 'summerImageCount' not in p and Path(p['input'][1]['path']).is_file()
        result={'turn':{'id':'turn'}}
    elif name=='thread/turns/list':
        result={'data':[json.loads(Path('turn.json').read_text())]}
    elif name=='config/read':
        result={'config':{'secret':'not-for-remote','model':'test','model_reasoning_effort':'low'}}
    elif name=='account/rateLimits/read':
        assert p=={'excludeResetCreditDetails':True}
        plan=dict(limitId='codex',planType='prolite',secret='private-value',
                  primary=dict(usedPercent=0,windowDurationMins=300,resetsAt=1900000000,extra='private-value'),
                  secondary=dict(usedPercent=11,windowDurationMins=10080),
                  credits=dict(balance='0',unlimited=False,other='private-value'))
        result=dict(accountId='private-value',rateLimits=plan,rateLimitsByLimitId=dict(codex=plan),
                    rateLimitResetCredits=dict(availableCount=2,credits=[dict(id='private-value')]))
    print(json.dumps({'id':frame['id'],'result':result}),flush=True)
""")
        self.fake.chmod(0o700)
        self.session=str(uuid4())
        self.channel=str(uuid4())
        self.token=secrets.token_urlsafe(32)
        self.key=hashlib.sha256(self.token.encode()).hexdigest()
        self.n=port()
        self.seq=0
        self.cred=private(self.root/"token",{"token":self.token})
        self.exe=self.fake

    def start(self, *options):
        roots=[] if "--codex-projects" in options else ["--execute-root",str(self.project)]
        profile=private(self.root/"profile.json",dict(name="test",args=["bridge","--direct","--port",str(self.n),
            "--runtime-config",str(self.cred),"--codex",str(self.exe),*roots,"--codex-home",str(self.home),*options]))
        self.proc=subprocess.Popen([CLIENT,"runtime","start",profile],env=ENV,stderr=subprocess.DEVNULL)
        self.addCleanup(stop,self.proc)
        # A listening port alone may belong to another runtime.
        status = profile.with_suffix(".status")
        for _ in range(300):
            self.assertIsNone(self.proc.poll())
            state = json.loads(status.read_text()) if status.exists() else {}
            if state.get("pid") == self.proc.pid and state.get("state") == "等待连接":
                break
            time.sleep(.02)
        else:
            self.fail("bridge did not register")
        self.attach()
        self.command("open")

    def attach(self):
        self.s=connect(self.n)
        self.addCleanup(self.s.close)
        send(self.s,dict(key=self.key))
        hello=read(self.s)
        self.assertEqual(hello["runtimeToken"],self.token)
        self.project_files = hello.get("projectFiles",False)
        if self.seq: self.assertEqual(hello["session"],self.session)
        send(self.s,dict(session=self.session))

    def command(self,kind,frame=None):
        self.seq+=1
        self.last=dict(command=dict(sequence=self.seq,packet=dict(channel=self.channel,kind=kind,frame=frame)))
        send(self.s,self.last)

    def call(self,method,params=None,ack=True):
        self.command('frame',dict(id=self.seq+1,method=method,params=params or {}))
        for _ in range(100):
            batch=read(self.s)
            reply=next((p["frame"] for p in batch['packets'] if p['kind']=='frame' and p['frame'].get('id')==self.seq),None)
            if reply is None or ack:
                send(self.s,dict(ack=batch['firstSequence']+len(batch['packets'])-1))
            if reply is not None:
                self.batch=batch
                return reply
        self.fail('no reply')

    def test_only_read_runtime_limits_and_project_safe_fields(self):
        self.start()
        for method,params in [('account/read',{}),('account/rateLimitResetCredit/consume',{}),
                              ('account/rateLimits/read',{'excludeResetCreditDetails':False}),
                              ('account/rateLimits/read',{'excludeResetCreditDetails':True,'threadId':THREAD})]:
            self.assertIn('error', self.call(method,params))
        limits=self.call('account/rateLimits/read',dict(excludeResetCreditDetails=True))['result']
        self.assertNotIn('private-value',str(limits))
        self.assertEqual(limits['rateLimits'],limits['rateLimitsByLimitId']['codex'])
        self.assertEqual(limits['rateLimits']['primary'],dict(usedPercent=0,windowDurationMins=300,resetsAt=1900000000))
        self.assertEqual(limits['rateLimits']['secondary']['usedPercent'],11)
        self.assertEqual(limits['rateLimits']['credits']['balance'],'0')
        self.assertEqual(limits['rateLimitResetCredits'],{'availableCount':2})
        self.assertEqual((self.project/"calls").read_text().splitlines(),["account/rateLimits/read"])

    def test_codex_projects_follow_local_catalog(self):
        other=self.root/"another"
        other.mkdir()
        alias=self.root/"link"
        alias.symlink_to(other)
        def catalog(*folders):
            private(self.home/"projects.json",dict(data=[dict(id="one",name="demo",
                roots=[dict(path=str(r)) for r in folders])]))
        catalog(self.project, other, alias, self.home, self.root, "/")
        self.start("--codex-projects","--project-files")
        def listing(folder):
            return self.call("summer/projectFiles",dict(directory=str(folder),operation="list",path=[],args={}))["result"]
        self.assertIn("value", listing(other))
        self.assertIn("error", listing(self.home))
        roots=self.call("project/list")["result"]["data"][0]["roots"]
        self.assertEqual([r["path"] for r in roots],list(map(str,[self.project,other])))
        self.assertEqual(len(self.call("thread/list")["result"]["data"]),1)
        self.assertIn("error", self.call("thread/start",dict(cwd=str(other),sandbox="danger-full-access",approvalPolicy="never")))
        catalog(other)
        self.call("project/list")
        self.assertNotIn("value",listing(self.project))
        self.assertEqual(self.call("thread/list")["result"]["data"],[])
        self.assertIn("value",listing(other))

    def test_full_access_in_discovered_projects(self):
        private(self.home/"projects.json", dict(data=[dict(id="one", name="demo",
                roots=[dict(path=str(self.project))])]))
        self.start("--codex-projects", "--allow-full-access")
        self.assertFalse(self.project_files)
        params = dict(cwd=str(self.project), sandbox="danger-full-access", approvalPolicy="never")
        self.assertIn("error", self.call("thread/start", dict(params, cwd=str(self.home))))
        self.assertIn("error", self.call("thread/start", dict(params, approvalPolicy="on-request")))
        self.assertIn("result", self.call("thread/start", params))
        self.assertIn("result", self.call("thread/resume", dict(params, threadId=THREAD)))
        turn = dict(threadId=THREAD, sandboxPolicy={"type":"dangerFullAccess"}, approvalPolicy="never",
                    input=[dict(type="text", text="test")])
        self.assertIn("result", self.call("turn/start", turn))
        private(self.home/"projects.json", dict(data=[]))
        self.call("project/list")
        self.assertIn("error", self.call("thread/resume", dict(params, threadId=THREAD)))
        self.assertIn("error", self.call("turn/start", turn))

    def test_project_files_default_off(self):
        self.start()
        self.assertFalse(self.project_files)
        request = dict(directory=str(self.project), operation="list", path=[], args={})
        self.assertIn("error", self.call("summer/projectFiles", request))
        self.assertIn("error", self.call("summer/projectFiles/chunk", {"offset":0,"data":"abc"}))

    def test_project_files_over_bridge_without_codex(self):
        self.start("--project-files")
        self.assertTrue(self.project_files)
        folder = self.project / "中文"
        folder.mkdir()
        (folder / "link").symlink_to(self.cred)
        (folder / ".hidden").touch()
        (folder / "secrets.json").touch()
        def files(op="list", path=(), directory=folder, **args):
            return self.call("summer/projectFiles", dict(directory=str(directory), operation=op,
                                                        path=path, args=args))["result"]
        self.assertEqual(files(), {"value":[]})
        for path in ([".."], [".hidden"], ["link"], ["secrets.json"]):
            self.assertIn("error", files("preview", path))
        for directory in (self.root, self.home, folder / ".."):
            self.assertIn("error", files(directory=directory))
        self.assertIn("error", files("create"))
        self.assertIn("error", files("add", ["upload.txt"], offset=1, content=""))
        data = b"x" * (8 * 1024 * 1024)
        encoded = base64.b64encode(data).decode()
        size = 4 * 1024 * 1024
        for offset in (0, size):
            chunk = dict(offset=offset, data=encoded[offset:offset+size])
            self.assertEqual(self.call("summer/projectFiles/chunk", chunk)["result"]["offset"], offset+size)
        result = files("add", ["upload.txt"], offset=size*2, content=encoded[size*2:])
        self.assertEqual(result["value"]["size"], len(data))
        self.assertEqual((folder / "upload.txt").read_bytes(), data)
        self.assertEqual(files("add", ["upload.txt"], offset=0, content="")["error"], "CONFLICT")
        self.assertEqual(files()["value"][0]["name"], "upload.txt")
        self.assertTrue(files("preview", ["upload.txt"])["value"]["truncated"])
        read_result = files("read", ["upload.txt"], offset=1, maxBytes=6)["value"]
        self.assertEqual(base64.b64decode(read_result["content"]), data[1:7])
        self.assertFalse((self.project / "calls").exists())

    def test_lost_ack_and_replayed_command(self):
        self.start()
        self.call("thread/start",dict(cwd=str(self.project),approvalPolicy="on-request",sandbox="read-only"))
        self.call("turn/start",dict(threadId=THREAD,approvalPolicy="on-request",sandboxPolicy={"type":"readOnly"},
                                   input=[{"type":"text","text":"test"}]),ack=False)
        self.s.close()
        self.attach()
        send(self.s,self.last)
        replay=read(self.s)
        self.assertEqual(replay,self.batch)
        send(self.s,dict(ack=replay['firstSequence']+len(replay['packets'])-1))
        self.call("config/read",dict(includeLayers=False))
        self.assertEqual((self.project/"calls").read_text().splitlines().count("turn/start"),1)

    def test_shared_port_handoff_and_resume(self):
        # Both services deliberately reuse the same channel ID and command
        # sequences. A shared Worker or acknowledgement cursor would collide.
        self.start("--project-files")
        other = Runtime()
        other.setUp()
        self.addCleanup(other.doCleanups)
        other.n = self.n
        other.channel = self.channel
        with connect(self.n) as slow:
            slow.sendall(b"\x00")
            other.start()
        self.assertTrue(self.project_files)
        self.assertFalse(other.project_files)
        self.assertNotEqual(self.session, other.session)
        with connect(self.n) as bad:
            bad.settimeout(2)
            send(bad, {"key": "f"*64})
            with self.assertRaises((EOFError, ConnectionResetError)):
                read(bad)
        params = dict(operation="list",path=[],args={})
        self.assertIn("value", self.call("summer/projectFiles",dict(params,directory=str(self.project)))["result"])
        self.assertIn("error", self.call("summer/projectFiles",dict(params,directory=str(other.project)))["result"])
        self.assertIn("error", other.call("summer/projectFiles",dict(params,directory=str(other.project))))
        self.assertIn("error",other.call("thread/start",dict(cwd=str(self.project),sandbox="read-only",approvalPolicy="on-request")))
        self.assertIn("result",other.call("config/read",dict(includeLayers=False),ack=False))
        other.s.close()
        other.attach()
        self.assertEqual(read(other.s),other.batch)
        send(other.s,dict(ack=other.batch['firstSequence']+len(other.batch['packets'])-1))
        self.assertIn("result",self.call("config/read",dict(includeLayers=False)))
        # Stop the accepting job. The other TCP stream stays up, then that job
        # accepts reconnects on the very same port with its own resume state.
        stop(self.proc)
        self.assertIn("result",other.call("config/read",dict(includeLayers=False)))
        other.s.close()
        other.attach()
        self.assertIn("result",other.call("config/read",dict(includeLayers=False)))
        # A restarted process rejoins as a follower. No secrets get reissued.
        self.session = str(uuid4())
        self.seq = 0
        self.start("--project-files")
        self.assertIn("result",self.call("config/read",dict(includeLayers=False)))
        self.assertIn("result",other.call("config/read",dict(includeLayers=False)))

    def test_fragmented_hello_and_duplicate_registration(self):
        self.start()
        duplicate = json.loads((self.root/"profile.json").read_text())
        profile = private(self.root/"duplicate.json",duplicate)
        attempt = subprocess.run([CLIENT,"runtime","start",profile],env=ENV,capture_output=True,timeout=5)
        self.assertNotEqual(attempt.returncode,0)
        self.assertNotIn(self.token.encode(),attempt.stderr)
        self.assertIn("result",self.call("config/read",dict(includeLayers=False)))
        self.s.close()
        with connect(self.n) as client:
            raw = json.dumps(dict(key=self.key)).encode()
            wire = struct.pack("!I",len(raw))+raw
            for piece in (wire[:2],wire[2:8],wire[8:]):
                client.sendall(piece)
                time.sleep(.03)
            hello = read(client)
            self.assertEqual(hello["session"],self.session)
            self.assertEqual(hello["runtimeToken"],self.token)

    def test_scoped_threads_and_permissions(self):
        self.start()
        self.assertIn("error",self.call("getAuthStatus"))
        self.assertIn("error",self.call("thread/start",dict(cwd="/",sandbox="read-only",approvalPolicy="on-request")))
        self.assertIn("error",self.call("thread/start",dict(cwd=str(self.project),sandbox="danger-full-access",approvalPolicy="never")))
        self.assertNotIn("secret",self.call("config/read",dict(includeLayers=False))["result"]["config"])
        listing=self.call("thread/list")["result"]
        self.assertEqual(listing["readStates"],{THREAD:{}})
        self.assertEqual(len(listing["data"]),1)
        self.call("thread/read",dict(threadId=THREAD))
        for rev,result in [('stale','error'),('rev1','result')]:
            self.assertIn(result,self.call("thread/readState/update",dict(threadId=THREAD,expectedRevision=rev,operation={"type":"read"})))
        self.assertIn("error",self.call("thread/fork",dict(threadId=THREAD,path="/etc")))
        self.assertIn("error",self.call("thread/name/set",dict(threadId=THREAD,name="x")))

    def test_scoped_folder_and_pins(self):
        (self.project/"sub").mkdir()
        (self.project/".hidden").mkdir()
        (self.project/"link").symlink_to(self.home)
        with sqlite3.connect(self.home/".codex-global-state.sqlite") as db:
            db.execute('create table settings(scope text,key text,value text,primary key(scope,key))')
            db.execute('insert into settings values(?,?,?)',('global','app-server-project-id-by-legacy-project-id-by-host',
                       json.dumps({'local:'+str(self.home):{'alias':'one'}})))
        self.start()
        self.assertEqual(self.call("summer/projectFolders",dict(root=str(self.project),path=str(self.project),listChildren=True))["result"]["folders"],["sub"])
        self.assertIn("error",self.call("summer/projectPin",dict(projectId='one',pinned=True)))
        self.assertEqual(self.call("project/list")["result"]["data"][0]["roots"],[{"path":str(self.project)}])
        self.assertTrue(self.call("summer/projectPin",dict(projectId='one',pinned=True))["result"]["pinned"])
        self.assertEqual(self.call("project/list")["result"]["data"][0]["summerPinPosition"],0)

    def test_image_and_download(self):
        self.start()
        self.check_image_and_download("on-request", "read-only", "readOnly", "中文 (2).zip")

    def test_screenshot_can_be_outside_the_project_without_granting_folder_access(self):
        self.start()
        self.call("thread/list")
        self.call("thread/read", dict(threadId=THREAD))
        folder = self.root / "design"
        folder.mkdir()
        photo = folder / "桌面 效果图.png"
        photo.write_bytes(b"\x89PNG\r\n\x1a\n" + bytes(64))
        now = int(time.time())
        private(self.project / "turn.json", dict(
            id="turn", startedAt=now-1, completedAt=now+1, status="completed",
            items=[dict(type="agentMessage", phase="final_answer", text=f"![预览](<{photo}>)")]))
        request = dict(threadId=THREAD, turnId="turn",
                       imageId="shot-" + hashlib.sha256(str(photo).encode()).hexdigest())
        method = "summer/image/screenshot"
        self.assertIn("error", self.call(method, dict(request, path=str(photo))))
        self.assertNotIn("chunk", self.call(method, dict(request, turnId="other"))["result"])
        result = self.call(method, request)["result"]
        self.assertEqual(base64.b64decode(result["chunk"]), photo.read_bytes())
        self.assertNotIn(str(folder), str(result))
        listing = self.call("summer/projectFolders",
                            dict(root=str(folder), path=str(folder), listChildren=True))
        self.assertEqual(listing["result"], {"valid": False})

    def test_visualization_uses_the_scoped_turn_file_channel(self):
        self.start()
        self.call("thread/list")
        self.call("thread/read", dict(threadId=THREAD))
        widget = self.home / "visualizations" / "2026/12/31" / THREAD / "interactive.html"
        widget.parent.mkdir(parents=True)
        widget.write_bytes(b"<div>chart</div>")
        ref = "\ue200visualize\ue202" + json.dumps(dict(path=str(widget))) + "\ue201"
        now = int(time.time())
        private(self.project / "turn.json", dict(
            id="turn", startedAt=now-2, completedAt=now+1, status="completed",
            items=[dict(type="agentMessage", phase="final_answer", text=ref)]))
        key = hashlib.sha256(("visualize:" + str(widget)).encode()).hexdigest()
        params = dict(threadId=THREAD, turnId="turn", fileId="file-" + key)
        method = "summer/file/read"
        self.assertIn("error", self.call(method, dict(params, path=str(widget))))
        self.assertNotIn("chunk", self.call(method, dict(params, turnId="other"))["result"])
        part = self.call(method, params)["result"]
        self.assertEqual(base64.b64decode(part["chunk"]), widget.read_bytes())
        self.assertNotIn(str(widget.parent), str(part))

    def test_input_image_and_desktop_citation_share_the_turn_file_channel(self):
        self.start()
        self.call("thread/list")
        self.call("thread/read", dict(threadId=THREAD))
        photo = self.home / "summer-input-images" / THREAD / "turn-demo" / "0.png"
        photo.parent.mkdir(parents=True)
        photo.write_bytes(b"\x89PNG\r\n\x1a\n" + bytes(800000))
        deck = self.project / "中文 100% #2.pptx"
        deck.write_bytes(b"deck")
        now = int(time.time())
        citation = f':codex-file-citation{{path="{deck}" purpose="output"}}'
        user = dict(id="item", type="userMessage", content=[
            dict(type="text", text="hello"), dict(type="localImage", path=str(photo))])
        answer = dict(type="agentMessage", phase="final_answer", text=citation)
        turn = dict(id="turn", startedAt=now, completedAt=now+1, status="completed", items=[user, answer])
        def save():
            private(self.project / "turn.json", turn)
        save()
        history = self.call("thread/turns/list", dict(threadId=THREAD))["result"]
        self.assertNotIn(str(photo), json.dumps(history))
        def request(kind, key, **extra):
            params = dict(threadId=THREAD, turnId="turn", fileId=kind+hashlib.sha256(key.encode()).hexdigest())
            return self.call("summer/file/read", {**params, **extra})
        self.assertIn("error", request("input-", "item:image:1", path=str(photo)))
        self.assertEqual(request("input-", "item:image:0")["result"], {})
        self.assertNotIn("chunk", request("input-", "item:image:1", turnId="other")["result"])
        first = request("input-", "item:image:1")["result"]
        last = self.call("summer/file/next", dict(offset=768*1024))["result"]
        self.assertEqual(base64.b64decode(first["chunk"])+base64.b64decode(last["chunk"]), photo.read_bytes())
        self.assertEqual(base64.b64decode(request("file-", str(deck))["result"]["chunk"]), b"deck")
        for text in [citation.replace('"output"', '"source"'), chr(96)+citation+chr(96), "~~~\n"+citation+"\n~~~"]:
            answer["text"] = text
            save()
            self.assertEqual(request("file-", str(deck))["result"], {})
        user["content"][1]["path"] = str(deck)
        save()
        self.assertEqual(request("input-", "item:image:1")["result"], {})

    def test_all_projects_full_access_image_and_download(self):
        private(self.home/"projects.json", dict(data=[dict(id="one", name="demo",
                roots=[dict(path=str(self.project))])]))
        self.start("--codex-projects", "--allow-full-access", "--project-files")
        self.assertTrue(self.project_files)
        self.check_image_and_download("never", "danger-full-access", "dangerFullAccess", "中文 (2).pptx")

    def check_image_and_download(self, approval, sandbox, policy, filename):
        self.assertIn("result", self.call("thread/start",dict(cwd=str(self.project),approvalPolicy=approval,sandbox=sandbox)))
        data=b'\x89PNG\r\n\x1a\n'+bytes(64)
        up=dict(threadId=THREAD,index=0,offset=0,size=len(data),chunk=base64.b64encode(data).decode())
        self.assertIn("error",self.call("summer/image/upload",dict(up,offset=1)))
        self.assertEqual(self.call("summer/image/upload",up)["result"]["offset"],len(data))
        self.assertIn("result",self.call("turn/start",dict(threadId=THREAD,approvalPolicy=approval,sandboxPolicy={"type":policy},
                     input=[dict(type="text",text="image")],summerImageCount=1)))
        self.assertEqual(next(self.home.rglob('0.png')).read_bytes(),data)
        self.assertIn("result",self.call("thread/read",dict(threadId=THREAD)))
        now=int(time.time())
        doc=self.project/filename
        doc.write_bytes(b'a'*(768*1024)+b'final')
        private(self.project/'turn.json',dict(id='turn',startedAt=now-1,completedAt=now+1,status='completed',
                items=[dict(type='agentMessage',text=f'[下载](<{doc.name}>)')]))
        req=dict(threadId=THREAD,turnId="turn",fileId="file-"+hashlib.sha256(doc.name.encode()).hexdigest())
        self.assertIn("error",self.call('summer/file/read',dict(req,path=str(doc))))
        first=self.call('summer/file/read',req)['result']
        last=self.call('summer/file/next',dict(offset=768*1024))['result']
        self.assertEqual(base64.b64decode(first['chunk'])+base64.b64decode(last['chunk']),doc.read_bytes())
        self.call('summer/file/read',req)
        doc.write_bytes(b'changed')
        self.assertIn("error",self.call('summer/file/next',dict(offset=768*1024)))

    @unittest.skipUnless(os.environ.get("SUMMER_CODEX_BINARY"),"real App Server probe")
    def test_real_codex(self):
        self.exe=Path(os.environ["SUMMER_CODEX_BINARY"])
        self.start()
        self.assertIn("result",self.call("initialize",dict(clientInfo=dict(name="summer_development",version="1.0.0"),
                                                           capabilities=dict(experimentalApi=True))))
        self.command("frame",{"method":"initialized"})
        self.assertIn("config",self.call("config/read",dict(includeLayers=False))["result"])
        self.assertIn("data",self.call("project/list",dict(limit=5))["result"])
        self.command('close')

if __name__=="__main__":
    unittest.main()
