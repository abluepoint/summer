"""Exercise both native stdio adapters behind the authenticated TCP bridge."""
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
import unittest
from uuid import uuid4

from test_runtime import CLIENT, connect, port, private, read, send, stop

FAKE = r"""
import json, os, sys
def get():
    return json.loads(input())
def emit(**frame):
    print(json.dumps(frame),flush=True)

sid="dc7bc236-7365-4a92-9a25-54fc64ab7a20"
init=get()
if "--profile" in sys.argv:
    catalog="--patch" in sys.argv
    assert sys.argv[1:3] == ["--profile","acp"]
    assert os.environ["DSH_PERMISSION_MODE"]==("read-only" if catalog else "workspace-write")
    if catalog:
        with open(sys.argv[4]) as f: assert json.load(f)[0]["id"]=="session-persistence-jsonl"
    assert init["method"]=="initialize"
    def rpc(**frame): emit(jsonrpc="2.0",**frame)
    rpc(id=1,result=dict(protocolVersion=1,agentInfo=dict(name="deepseek-harness-acp"),
        agentCapabilities=dict(sessionCapabilities=dict(resume={},close={}))))
    opened=get()
    assert opened["params"]["cwd"]==os.getcwd() and opened["params"]["mcpServers"]==[]
    resume=opened["method"]=="session/resume"
    assert opened["method"]=="session/new" or (resume and opened["params"]["sessionId"]==sid)
    def config(model="basic",effort="high"):
        rows=[dict(id="model",type="select",currentValue=model,options=[
              dict(group="local",options=[dict(value="basic",name="Basic"),dict(value="advanced",name="Pro")])])]
        if model=="advanced":
            rows.append(dict(id="reasoning_effort",type="select",currentValue=effort,
                        options=[dict(value=v,name=v) for v in ["off","high","max"]]))
        return rows
    rpc(id=2,result=dict(configOptions=config(),**({} if resume else dict(sessionId=sid))))
    p=get()
    if p["method"]=="session/set_config_option":
        assert p["params"]==dict(sessionId=sid,configId="model",value="advanced")
        rpc(id=p["id"],result=dict(configOptions=config("advanced")))
        if catalog: sys.exit(0)
        p=get()
        assert p["method"]=="session/set_config_option"
        assert p["params"]==dict(sessionId=sid,configId="reasoning_effort",value="max")
        rpc(id=p["id"],result=dict(configOptions=config("advanced","max")))
        p=get()
        assert p["params"]["prompt"][0]["text"]=="selected"
    assert p["method"]=="session/prompt" and p["params"]["sessionId"]==sid
    prompt=p["params"]["prompt"][0]["text"]
    if prompt.startswith("error:"):
        rpc(id=3,error=dict(code=-32603,message=prompt[6:]))
        sys.exit(0)
    if resume:
        if prompt=="selected":
            rpc(method="session/update",params=dict(sessionId=sid,update=dict(sessionUpdate="agent_message_chunk",content=dict(type="text",text="hello"))))
        assert get()["method"]=="session/cancel"
        rpc(id=3,result=dict(stopReason="cancelled"))
    else:
        def update(session=sid,**body): rpc(method="session/update",params=dict(sessionId=session,update=body))
        update("foreign",sessionUpdate="agent_message_chunk",content=dict(type="text",text="hidden"))
        update("foreign",sessionUpdate="usage_update",used=123,size=5000)
        update(sessionUpdate="usage_update",used=321,size=0)
        update(sessionUpdate="usage_update",used=9120,size=1000000)
        update(sessionUpdate="tool_call",toolCallId="tool",title="edit note")
        rpc(id=41,method="session/request_permission",params=dict(sessionId=sid,toolCall=dict(toolCallId="tool"),
            options=[dict(kind="allow_always",optionId="never"),dict(kind="allow_once",optionId="once")]))
        decision=get()
        assert decision["id"]==41 and decision["result"]["outcome"]["optionId"]=="once"
        update(sessionUpdate="tool_call_update",toolCallId="tool",status="completed")
        update(sessionUpdate="agent_message_chunk",content=dict(type="text",text="hello"))
        rpc(id=3,result=dict(stopReason="end_turn"))
    closing=get()
    assert closing["method"]=="session/close" and closing["params"]==dict(sessionId=sid)
    with open("closed","a") as marker: marker.write(sid+"\n")
    rpc(id=closing["id"],result={})
else:
    assert "--restricted" in sys.argv and "--strict-mcp-config" in sys.argv
    assert init["request"]["subtype"]=="initialize"
    models=[dict(value="default",displayName="Default"),dict(value="sonnet",displayName="Sonnet",
        supportsEffort=True,supportedEffortLevels=["low","high","max"])]
    emit(type="control_response",response=dict(subtype="success",request_id="init",
        response=dict(models=models,account=dict(email="private-value"))))
    if "--no-session-persistence" in sys.argv:
        if os.path.exists("usage"):
            request=get()
            assert request["request"]==dict(subtype="get_usage",skip_behaviors=True)
            limits=dict(five_hour=dict(utilization=1.5,resets_at="2027-01-01T01:00:00Z"),
                seven_day=dict(utilization=100),seven_day_opus=dict(utilization=None),
                model_scoped=[dict(display_name="Fable",utilization=21)])
            emit(type="control_response",response=dict(subtype="success",request_id=request["request_id"],
                response=dict(subscription_type="max",rate_limits_available=True,rate_limits=limits,
                    behaviors=dict(agents=["private-value"]),session={"private":"private-value"})))
        sys.exit(0)
    user=get()
    if user["message"]["content"]=="selected":
        assert sys.argv[sys.argv.index("--model")+1]=="sonnet"
        assert sys.argv[sys.argv.index("--effort")+1]=="max"
    assert user["type"]=="user"
    emit(type="system",subtype="init",session_id=sid)
    if user["message"]["content"]!="legacy":
        assert get()["request"]["subtype"]=="get_context_usage"
        emit(type="control_response",response=dict(subtype="success",request_id="context",
            response=dict(totalTokens=9120,maxTokens=1000000,memoryFiles=["private-value"])))
    if "--resume" in sys.argv:
        assert sys.argv[-1]==sid
        if user["message"]["content"]=="selected":
            emit(type="assistant",session_id=sid,message=dict(content=[dict(type="text",text="hello")]))
        assert get()["request"]["subtype"]=="interrupt"
        emit(type="result",session_id=sid,is_error=True,terminal_reason="interrupted")
    else:
        emit(type="assistant",session_id=sid,message=dict(content=[dict(type="tool_use",id="tool",name="Edit")]))
        emit(type="control_request",request_id="original",request=dict(subtype="can_use_tool",tool_name="Edit",input=dict(file_path="note")))
        answer=get()["response"]
        assert answer["request_id"]=="original" and answer["response"]==dict(behavior="allow",updatedInput=dict(file_path="note"))
        emit(type="user",session_id=sid,message=dict(content=[dict(type="tool_result",tool_use_id="tool")]))
        emit(type="stream_event",session_id=sid,event=dict(type="content_block_delta",delta=dict(type="text_delta",text="hello")))
        emit(type="assistant",session_id=sid,message=dict(content=[dict(type="text",text="hello")]))
        emit(type="assistant",session_id=sid,parent_tool_use_id="child",message=dict(usage=dict(input_tokens=999)))
        emit(type="assistant",session_id=sid,message=dict(model="main",usage=dict(input_tokens=4911,
            cache_read_input_tokens=4096,cache_creation_input_tokens=13,output_tokens=113)))
        emit(type="result",subtype="success",is_error=False,result="hello",session_id=sid,
             modelUsage=dict(main=dict(inputTokens=90000,contextWindow=1000000)))
"""

class AgentProviders(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base=Path(tmp.name).resolve()
        self.project=self.base/"work"
        self.project.mkdir()
        self.fake=self.base/"agent"
        self.fake.write_text("#!"+sys.executable+"\n"+FAKE)
        self.fake.chmod(0o700)
        self.credential=private(self.base/"token",{"token":secrets.token_urlsafe(32)})
        self.seq=0

    def start(self, provider):
        import hashlib
        n=port()
        proc=subprocess.Popen([CLIENT,"runtime","bridge","--provider",provider,"--agent",self.fake,
            "--direct","--port",str(n),"--runtime-config",self.credential,"--execute-root",self.project],
            env=dict(os.environ,HOME=str(self.base)))
        self.addCleanup(stop,proc)
        self.sock=connect(n)
        self.addCleanup(self.sock.close)
        token=json.loads(self.credential.read_text())["token"]
        send(self.sock,dict(key=hashlib.sha256(token.encode()).hexdigest()))
        hello=read(self.sock)
        self.provider="CLAUDE_AGENT_SDK" if provider=="claude" else "DEEPSEEK_HARNESS"
        self.assertEqual(self.provider,hello["provider"])
        send(self.sock,dict(session=str(uuid4())))

    def command(self,kind,frame=None):
        self.seq+=1
        send(self.sock,dict(command=dict(sequence=self.seq,packet=dict(channel=self.channel,kind=kind,frame=frame))))

    def execute(self, **changes):
        self.channel=str(uuid4())
        self.command("open")
        params=dict(provider=self.provider,cwd=str(self.project),prompt="test",workspaceWrite=True)
        params.update(changes)
        self.command("frame",dict(id=1,method="summer/agent/run",params=params,contextUsage=params["prompt"]!="legacy"))
        events=[]
        for _ in range(40):
            batch=read(self.sock)
            send(self.sock,dict(ack=batch["firstSequence"]+len(batch["packets"])-1))
            for packet in batch["packets"]:
                if packet["channel"]!=self.channel: continue
                self.assertEqual(packet["kind"],"frame")
                frame=packet["frame"]
                if frame.get("id")==1:
                    self.command("close")
                    return events,frame
                events.append(frame)
                if frame.get("method")=="summer/agent/approval":
                    self.command("frame",dict(id=frame["id"],result=dict(allow=True)))
                if ((frame.get("method")=="summer/agent/session" and "sessionId" in changes and not changes.get("model"))
                        or (frame.get("method")=="summer/agent/text" and "sessionId" in changes and changes.get("model"))):
                    self.command("frame",dict(method="summer/agent/interrupt"))
        self.fail("No terminal event")

    def round_trip(self, provider):
        self.start(provider)
        for invalid in [dict(cwd=str(self.base)),dict(provider="CODEX_APP_SERVER"),dict(fullAccess=True),dict(sessionId=str(uuid4()))]:
            self.assertIn("error",self.execute(**invalid)[1])
        events,reply=self.execute()
        self.assertEqual(reply["result"]["status"],"SUCCEEDED")
        usage=[e["params"] for e in events if e["method"]=="summer/agent/contextUsage"]
        self.assertEqual(usage,[dict(usedTokens=n,windowTokens=1000000) for n in
            ([9120,9133] if provider=="claude" else [9120])])
        events=[e for e in events if e["method"]!="summer/agent/contextUsage"]
        self.assertEqual([e["method"].split("/")[-1] for e in events],
                         ["session","step","approval","resolved","step","text"])
        self.assertEqual(events[-1]["params"]["text"],"hello")
        session=events[0]["params"]["sessionId"]
        events,reply=self.execute(sessionId=session)
        self.assertEqual(reply["result"]["status"],"INTERRUPTED")

    def test_old_server_receives_no_usage_notifications(self):
        self.start("claude")
        events,done=self.execute(prompt="legacy")
        self.assertEqual(done["result"]["status"],"SUCCEEDED")
        self.assertFalse(any("contextUsage" in e["method"] for e in events))

    def test_claude(self):
        self.round_trip("claude")

    def test_deepseek(self):
        self.round_trip("deepseek")
        self.assertEqual(len((self.project/"closed").read_text().splitlines()), 2)

    def test_deepseek_terminal_errors_are_sanitized_and_distinct_from_uncertain_delivery(self):
        self.start("deepseek")
        for message, expected in [
            ('Internal error: turn failed: llm-deepseek: no API key for provider route "test"',
             dict(status="FAILED", failureCode="AUTHENTICATION_FAILED")),
            ("Internal error: turn failed: rejected by model", dict(status="FAILED")),
            ("Internal error: lost response after enqueue", dict(status="UNKNOWN")),
        ]:
            events, reply = self.execute(prompt="error:" + message + " private-value")
            self.assertEqual([e["method"] for e in events], ["summer/agent/session"])
            self.assertEqual(reply, dict(id=1, result=expected))
            self.assertNotIn("private-value", str(events))

    def models(self, provider, model, levels):
        self.start(provider)
        self.assertIn("error", self.catalog("models", cwd=str(self.project)))
        catalog=self.catalog("models")["result"]
        self.assertNotIn("private-value",str(catalog))
        self.assertEqual([o["efforts"] for o in catalog["options"]],[[],levels])
        self.assertEqual(catalog["options"][1]["model"],model)
        self.assertIn("error",self.execute(effort="high")[1])
        self.assertIn("error",self.execute(model="--resume",effort="--help")[1])
        _,invalid=self.execute(model=catalog["defaultModel"],effort="max")
        self.assertEqual(invalid["result"]["failureCode"],"MODEL_UNAVAILABLE")
        events,done=self.execute(model=model, effort="max", prompt="selected")
        self.assertEqual(done["result"]["status"],"SUCCEEDED")
        self.assertTrue(any(e["params"].get("text")=="hello" for e in events))
        _,resumed=self.execute(model=model,effort="max",prompt="selected",sessionId=events[0]["params"]["sessionId"])
        self.assertEqual(resumed["result"]["status"],"INTERRUPTED")

    def test_claude_models_and_effort(self):
        self.models("claude","sonnet",["low","high","max"])

    def test_claude_rate_limits_are_a_read_only_query(self):
        self.start("claude")
        (self.project/"usage").touch()
        self.assertIn("error",self.catalog("rateLimits",prompt="unwanted"))
        result=self.catalog("rateLimits")["result"]
        self.assertNotIn("private-value",str(result))
        self.assertEqual(result["planType"], "max")
        self.assertEqual([(r["name"],r["windowDurationMins"],r["usedPercent"]) for r in result["windows"]],
                         [(None,300,1.5),(None,10080,100),("Fable",10080,21)])
        self.assertEqual(result["windows"][0]["resetsAt"], "2027-01-01T01:00:00Z")

    def test_deepseek_does_not_run_a_prompt_to_query_limits(self):
        self.start("deepseek")
        self.assertIn("error",self.catalog("rateLimits"))

    def test_deepseek_models_and_effort(self):
        self.models("deepseek","advanced",["off","high","max"])

    def catalog(self, kind="projects", **params):
        self.channel = str(uuid4())
        self.command("open")
        self.command("frame", dict(id=1, method="summer/agent/"+kind, params=params))
        for _ in range(10):
            batch = read(self.sock)
            send(self.sock, dict(ack=batch["firstSequence"] + len(batch["packets"]) - 1))
            for packet in batch["packets"]:
                if packet["channel"] == self.channel:
                    self.command("close")
                    return packet["frame"]
        self.fail("No catalog response")

    def test_deepseek_catalog_is_live_and_filters_inactive_or_unauthorized_paths(self):
        self.start("deepseek")
        self.assertEqual(self.catalog()["result"]["directories"], [])
        path = self.base / ".dsh" / "storages" / "workspace.json"
        path.parent.mkdir(parents=True)
        for name in ["one", "two", ".private", "unrelated"]:
            (self.project / name).mkdir()
        (self.project / "alias").symlink_to(self.project / "one")
        records = {k: {"path": str(self.project / k)} for k in
                   ["one", "two", ".private", "alias", "missing"]}
        records["other"] = {"path": str(self.base)}
        private(path, {"global": {"workspaceIds": ["one", "alias", ".private", "missing", "other"]},
                       "tables": {"workspaces": records}})
        self.assertEqual(self.catalog()["result"]["directories"], [str(self.project / "one")])
        self.assertIn("error", self.catalog(path=str(self.base)))
        # 0.4 moved directory resources to environments. A missing reference
        # cannot fall back to an old path or someone else's environment.
        private(path, {"global": {"workspaceIds": ["one", "stale"]}, "tables": {
            "workspaces": {
                "one": {"defaultEnvironmentId": "active"},
                "stale": {"defaultEnvironmentId": "missing", "path": str(self.project / "one")},
                "inactive": {"defaultEnvironmentId": "old"},
            },
            "environments": {
                "active": {"resources": [
                    {"kind": "dir", "path": str(self.project / "two")},
                    {"kind": "file", "path": str(self.project / "one")},
                    {"kind": "dir", "path": str(self.base)},
                    {"kind": "dir", "path": str(self.project / "alias")},
                ]},
                "old": {"resources": [{"kind": "dir", "path": str(self.project / "unrelated")}]},
            },
        }})
        self.assertEqual(self.catalog()["result"]["directories"], [str(self.project / "two")])

    def test_claude_uses_native_project_paths_without_decoding_directory_names(self):
        self.start("claude")
        (self.project / "web").mkdir()
        (self.project / "api").mkdir()
        private(self.base / ".claude.json", {"projects": {str(self.project / "web"): {}, str(self.base): {}}})
        root = self.base / ".claude" / "projects" / "encoded"
        root.mkdir(parents=True)
        private(root / "sessions-index.json", {"originalPath": str(self.project / "api"),
                "entries": [{"projectPath": str(self.project / "web")}]})
        self.assertEqual(self.catalog()["result"]["directories"],
                         [str(self.project / "api"), str(self.project / "web")])
