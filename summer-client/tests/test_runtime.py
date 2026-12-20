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
        result={'data':[{'id':'one','name':'demo','roots':[{'path':os.getcwd()},{'path':'/'}]}]}
    elif name=='turn/start':
        if len(p['input'])>1:
            assert 'summerImageCount' not in p and Path(p['input'][1]['path']).is_file()
        result={'turn':{'id':'turn'}}
    elif name=='thread/turns/list':
        result={'data':[json.loads(Path('turn.json').read_text())]}
    elif name=='config/read':
        result={'config':{'secret':'not-for-remote','model':'test','model_reasoning_effort':'low'}}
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
        profile=private(self.root/"profile.json",dict(name="test",args=["bridge","--direct","--port",str(self.n),
            "--runtime-config",str(self.cred),"--codex",str(self.exe),"--execute-root",str(self.project),"--codex-home",str(self.home),*options]))
        self.proc=subprocess.Popen([CLIENT,"runtime","start",profile],env=ENV,stderr=subprocess.DEVNULL)
        self.addCleanup(stop,self.proc)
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
        self.call("thread/start",dict(cwd=str(self.project),approvalPolicy="on-request",sandbox="read-only"))
        data=b'\x89PNG\r\n\x1a\n'+bytes(64)
        up=dict(threadId=THREAD,index=0,offset=0,size=len(data),chunk=base64.b64encode(data).decode())
        self.assertIn("error",self.call("summer/image/upload",dict(up,offset=1)))
        self.assertEqual(self.call("summer/image/upload",up)["result"]["offset"],len(data))
        self.assertIn("result",self.call("turn/start",dict(threadId=THREAD,approvalPolicy="on-request",sandboxPolicy={"type":"readOnly"},
                     input=[dict(type="text",text="image")],summerImageCount=1)))
        self.assertEqual(next(self.home.rglob('0.png')).read_bytes(),data)
        self.assertIn("result",self.call("thread/read",dict(threadId=THREAD)))
        now=int(time.time())
        doc=self.project/'中文 (2).zip'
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
