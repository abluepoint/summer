"""The desktop contract uses stdin, never command-line credentials."""
import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path
from uuid import uuid4

from test_runtime import CLIENT, private, port


class Management(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home = Path(temp.name).resolve()
        self.base = self.home / "Library/Application Support/abluepoint/summer-client"
        self.folder = self.base / "runtime"
        self.folder.mkdir(mode=0o700, parents=True)
        self.base.chmod(0o700)
        self.roots = [self.home / name for name in ["项目 一", "demo"]]
        for path in self.roots + [self.home / ".codex"]:
            path.mkdir()
        self.token = "z" * 43
        self.secret = private(self.home / "connection.json", {"token": self.token})
        self.number = port()
        self.source = dict(name="work", args=[
            "bridge", "--direct", "--port", str(self.number), "--runtime-config", str(self.secret),
            "--codex", "/usr/bin/true", "--execute-root", str(self.roots[0]),
            "--allow-full-access", "--execute-root", str(self.roots[1])])
        self.file = private(self.folder / "fixture.json", self.source)

    def request(self, action, *, fail=False, **params):
        result = subprocess.run([CLIENT, "manage"], text=True, capture_output=True,
                                env=dict(os.environ, HOME=str(self.home)),
                                input=json.dumps(dict(version=1, action=action, **params)), check=True)
        self.assertNotIn(self.token, result.stdout + result.stderr)
        reply = json.loads(result.stdout)
        self.assertEqual(reply["ok"], not fail, reply.get("error"))
        return reply

    def row(self):
        return self.request("list")["rows"][0]

    def test_round_trip(self):
        original = self.file.read_bytes()
        row = self.row()
        edit = row["config"]
        self.assertEqual(edit["roots"], list(map(str, self.roots)))
        self.assertTrue(edit["full"])
        edit["name"] = "已改名"
        self.request("validate", config=edit)
        self.assertEqual(self.file.read_bytes(), original)
        self.request("save", config=edit)
        self.assertEqual(self.row()["config"]["id"], edit["id"])
        self.assertEqual(self.row()["config"]["roots"], edit["roots"])
        self.assertEqual(json.loads(self.secret.read_text()), {"token": self.token})
        self.assertTrue(any(f.read_bytes() == original for f in (self.base/"backups").rglob("*") if f.is_file()))
        self.request("save", fail=True, config=edit)
        self.assertEqual(self.row()["config"]["name"], edit["name"])

    def test_conflict_and_unknown(self):
        draft = dict(self.row()["config"], id="", revision="", name="test",
                     address="https://example.org/api/v1",runtimeId=str(uuid4()))
        self.request("save", config=draft, secret=self.token, fail=True)
        self.source["args"] += ["--future-option"]
        private(self.file, self.source)
        self.assertTrue(self.row()["error"])
        self.assertEqual(json.loads(self.file.read_text()), self.source)

    def second_runtime(self, original):
        return dict(original, id="", revision="", name="second", full=False,
                    address="http://127.0.0.1:8080/api/v1", runtimeId=str(uuid4()))

    def test_agent_provider_round_trip_does_not_inherit_codex_grants(self):
        codex = self.row()["config"]
        self.assertEqual(codex["provider"], "CODEX_APP_SERVER")
        for index, provider in enumerate(("CLAUDE_AGENT_SDK", "DEEPSEEK_HARNESS")):
            draft = dict(self.second_runtime(codex), name=provider, provider=provider)
            token = ("x" if index == 0 else "y") * 43
            self.request("validate", config=dict(draft, full=True), secret=token, fail=True)
            self.request("validate", config=dict(draft, codexProjects=True, roots=[]), secret=token, fail=True)
            self.request("save", config=draft, secret=token)
            rows = self.request("list")["rows"]
            loaded = next(row["config"] for row in rows if row["liveName"] == provider)
            self.assertEqual(loaded["provider"], provider)
            self.assertFalse(loaded["full"])
            self.assertEqual(loaded["roots"], codex["roots"])
            self.request("validate", config=dict(loaded, provider="CODEX_APP_SERVER"), fail=True)
        self.assertEqual(len(self.request("list")["rows"]), 3)

    def test_shared_port_requires_distinct_credentials_and_runtime_profiles(self):
        import socket
        draft = self.second_runtime(self.row()["config"])
        other = "x"*43
        self.assertIn("凭据", self.request("validate",config=draft,secret=self.token,fail=True)["error"])
        with socket.socket() as foreign:
            foreign.bind(("127.0.0.1", self.number))
            foreign.listen()
            self.request("validate",config=draft,secret=other,fail=True)
        self.request("save",config=draft,secret=other)
        rows = self.request("list")["rows"]
        self.assertEqual(len(rows),2)
        second = next(r["config"] for r in rows if r["liveName"]=="second")
        self.assertEqual(second["port"],str(self.number))
        self.request("save",config=second,secret=self.token,fail=True)
        net = dict(kind="network",name="management",mode="push",listen="127.0.0.1",
                   port=second["port"],role="client",cache=True)
        self.request("validate",config=net,secret=other,fail=True)

    @unittest.skipUnless(os.environ.get("SUMMER_TEST_LAUNCHD"), "user launchd")
    def test_shared_runtime_lifecycle(self):
        self.file = self.file.rename(self.folder / (uuid4().hex + ".json"))
        first = self.row()["config"]
        def rows():
            return {r["liveName"]:r for r in self.request("list")["rows"]}
        try:
            self.request("start",config=first)
            self.request("save",config=self.second_runtime(first),secret="x"*43)
            self.request("start",config=rows()["second"]["config"])
            live = rows()
            self.assertTrue(all(r["listening"] and r["running"] for r in live.values()))
            self.assertTrue(live["work"]["liveFullAccess"])
            self.assertFalse(live["second"]["liveFullAccess"])
            self.request("stop",config=first,confirmed=True)
            remaining = rows()["second"]
            self.assertEqual(remaining["pid"],live["second"]["pid"])
            self.assertTrue(remaining["listening"])
            self.request("start",config=first)
            self.assertTrue(all(r["listening"] and r["running"] for r in rows().values()))
        finally:
            for r in rows().values():
                if r["running"]:
                    self.request("stop",config=r["config"],confirmed=True)

    def test_files_switch_reuses_bridge_and_execution_roots(self):
        edit = dict(self.row()["config"], files=True)
        self.request("save", config=edit, confirmed=True)
        enabled = self.row()["config"]
        self.assertTrue(enabled["files"])
        self.assertEqual(enabled["roots"], edit["roots"])
        self.assertIn("--project-files", json.loads(self.file.read_text())["args"])
        self.assertFalse((self.base / "files" / "fixture.json").exists())
        self.request("save", config=dict(enabled, files=False), confirmed=True)
        self.assertNotIn("--project-files", json.loads(self.file.read_text())["args"])
        self.assertFalse(self.row()["config"]["files"])

    def test_all_projects_requires_explicit_full_access(self):
        edit=dict(self.row()["config"], codexProjects=True, files=True)
        self.request("save",config=edit,confirmed=True,fail=True)
        edit.update(roots=[],full=False)
        self.request("save",config=edit,fail=True)
        self.request("save",config=edit,confirmed=True)
        row=self.row()
        self.assertTrue(row["liveCodexProjects"])
        self.assertFalse(row["config"]["full"])
        self.assertIn("--codex-projects",json.loads(self.file.read_text())["args"])
        self.assertIn("App Server",self.request("diagnose",config=row["config"],fail=True)["error"])
        enable = dict(row["config"], full=True)
        self.request("save", config=enable, fail=True)
        self.assertFalse(self.row()["config"]["full"])
        self.request("save", config=enable, confirmed=True)
        configured = self.row()["config"]
        self.assertTrue(configured["full"] and configured["codexProjects"] and configured["files"])
        self.assertIn("--allow-full-access", json.loads(self.file.read_text())["args"])
        self.request("save", config=dict(configured, full=False))
        self.assertNotIn("--allow-full-access", json.loads(self.file.read_text())["args"])
        self.assertTrue(self.row()["config"]["codexProjects"])

    def test_grant_is_independent(self):
        edit = self.row()["config"]
        edit.update(files=True, address="https://example.org/api/v1",runtimeId=str(uuid4()),
                    policy=dict(enterprise="tenant", owner="member", access="READ", roots=[str(self.roots[0])],
                                executable="/usr/bin/true", home=str(self.home/".codex")),
                    grants=[dict(project=str(uuid4()), enterprise="tenant", readers=[], writers=[], root=str(self.roots[1]))])
        self.request("save", config=edit, secret=self.token, confirmed=True)
        reopened = self.row()["config"]
        self.assertEqual(reopened["policy"], edit["policy"])
        self.assertEqual(reopened["grants"], edit["grants"])
        self.request("save", config=dict(reopened, grants=[]), confirmed=True, fail=True)
        self.request("save", config=dict(reopened, roots=[str(self.roots[1])]), confirmed=True, fail=True)
        self.assertEqual(self.row()["config"], reopened)

    def test_network_cache_and_redaction(self):
        folder = self.base / "network"
        folder.mkdir(mode=0o700)
        password = self.home / "password"
        password.write_text(self.token)
        password.chmod(0o600)
        cache = folder / "fixture.cache"
        private(cache, dict(mode="client",state="DISABLED",toml=""))
        private(folder/"fixture.json",dict(name="test-network",args=["--mode","client","--manage-listen",
            f"127.0.0.1:{port()}","--cache",str(cache),"--password-file",str(password)]))
        row = self.request("list")["rows"][1]
        self.assertIn("已停用",str(row["notes"]))
        data = '[client.services.one]\nlocal_addr = "127.0.0.1:%s"\ntoken = "%s"' % (self.number,self.token)
        private(cache,dict(revision=113,desired=dict(mode="client",state="READY",toml=data)))
        row = self.request("list")["rows"][1]
        self.assertIn("→ work",str(row["notes"]))
        self.assertNotIn("services.one", str(row["notes"]))
        pair = uuid4().hex
        data = (f'[client.services.connection_{pair}_preview_tcp]\n'
                f'type = "tcp"\nlocal_addr = "127.0.0.1:5174"\ntoken = "{self.token}"\n'
                f'[client.services.connection_{pair}_other_udp]\n'
                f'type = "udp"\nlocal_addr = "127.0.0.1:{self.number}"\n')
        private(cache, dict(revision=113, desired=dict(mode="client", state="READY", toml=data)))
        row = self.request("list")["rows"][1]
        self.assertIn("preview · TCP → 127.0.0.1:5174", row["notes"])
        self.assertIn(f"other · UDP → 127.0.0.1:{self.number}", row["notes"])
        self.assertNotIn(pair, str(row))
        self.assertEqual(row["targets"], ["127.0.0.1:5174"])
        self.assertNotIn("关联未确认", str(row["notes"]))
        self.request("save",config=dict(row["config"],name="new"))
        self.assertEqual(password.read_text(),self.token)
        self.assertEqual(json.loads(cache.read_text())["revision"],113)

    def test_manage_multiple_pushed_rules_without_changing_delivery(self):
        folder = self.base / "network"
        folder.mkdir(mode=0o700)
        password = self.home / "password"
        password.write_text(self.token)
        password.chmod(0o600)
        cache = folder / "edge.cache"
        pair = uuid4().hex
        text = (f'[client]\nremote_addr = "edge.example:443"\n'
                f'[client.services.connection_{pair}_preview_tcp]\n'
                f'type = "tcp"\nlocal_addr = "127.0.0.1:5174"\ntoken = "{self.token}"\n'
                f'[client.services.connection_{pair}_work_tcp]\n'
                f'type = "tcp"\nlocal_addr = "127.0.0.1:{self.number}"\ntoken = "{self.token}"\n')
        private(cache, dict(revision=5, desired=dict(mode="client", state="READY", toml=text)))
        private(folder / "edge.json", dict(name="edge", args=["--mode", "client", "--manage-listen",
            f"127.0.0.1:{port()}", "--cache", str(cache), "--password-file", str(password)]))
        def network():
            return self.request("list")["rows"][1]
        before = cache.read_bytes()
        row = network()
        self.assertNotIn(pair, str(row))
        self.assertNotIn("localRules", row["config"])
        group = row["offeredRules"]
        self.assertEqual(len(group["rules"]), 2)
        group["rules"][0]["port"] = "7000"
        group["rules"].pop()
        group["rules"].append(dict(name="extra", protocol="udp", port="7100"))
        edit = dict(row["config"], localRules=group)
        self.request("save", config=edit, fail=True)
        self.request("validate", config=edit)
        self.request("save", config=edit, confirmed=True)
        reopened = network()
        self.assertEqual(reopened["config"]["localRules"], group)
        self.assertEqual(reopened["targets"], ["127.0.0.1:7000"])
        self.assertIn("待匹配", str(reopened["notes"]))
        self.assertEqual(cache.read_bytes(), before)
        self.request("save", config=edit, confirmed=True, fail=True)
        for bad in [dict(name="preview", protocol="udp", port="7100"),
                    dict(name="extra", protocol="udp", port="65536")]:
            invalid = dict(group, rules=[group["rules"][0], bad])
            self.request("save", config=dict(reopened["config"],localRules=invalid),confirmed=True,fail=True)
        self.request("save", config=dict(reopened["config"],localRules=dict(group,rules=[])),confirmed=True)
        self.assertEqual(network()["targets"], [])
        self.request("save", config=dict(network()["config"],localRules=None),confirmed=True)
        self.assertEqual(network()["targets"], row["targets"])
        self.assertEqual(cache.read_bytes(), before)

    @unittest.skipUnless(os.environ.get("SUMMER_TEST_LAUNCHD"), "user launchd")
    def test_launchd(self):
        name = "fixture-" + uuid4().hex
        self.file = self.file.rename(self.folder / (name + ".json"))
        edit = self.row()["config"]
        self.request("start",config=edit)
        try:
            self.assertTrue(self.row()["running"])
            original = self.file.read_bytes()
            self.request("save",config=dict(edit,name="待生效",full=False))
            staged = self.row()
            self.assertTrue(staged["pending"])
            self.assertTrue(staged["liveFullAccess"])
            self.assertFalse(staged["config"]["full"])
            self.assertEqual(original,self.file.read_bytes())
            self.request("apply",config=staged["config"],confirmed=True)
            self.assertFalse(self.row()["pending"])
            self.assertFalse(self.row()["liveFullAccess"])
            self.assertEqual(self.row()["liveName"],"待生效")
            self.request("restart",config=self.row()["config"],confirmed=True)
        finally:
            if self.row().get("running"):
                self.request("stop",config=self.row()["config"],confirmed=True)
        edit=self.row()["config"]
        self.request("autostart",config=edit,enable=True)
        self.assertTrue(self.row()["auto"])
        self.request("autostart",config=edit,enable=False)
        self.assertFalse(self.row()["auto"])
        self.request("delete",config=edit,confirmed=True)
        self.assertEqual(self.request("list")["rows"],[])

    @unittest.skipUnless(os.environ.get("SUMMER_TEST_LAUNCHD"), "user launchd")
    def test_failed_apply_restores_process_and_draft(self):
        import socket
        # Make only the replacement file agent fail its private startup lock.
        import fcntl
        edit=dict(self.row()["config"],id="",revision="",port=str(port()),name="rollback",full=False,
                  address=f"http://127.0.0.1:{port()}/api/v1",runtimeId=str(uuid4()))
        self.request("save",config=edit,secret="b"*43)
        def row():
            return next(r for r in self.request("list")["rows"] if r["config"]["name"]=="rollback")
        before=row()["config"]
        self.request("start",config=before)
        try:
            updated=dict(before,files=True,policy=dict(enterprise="sample",owner="member",access="READ",
                roots=[str(self.roots[0])],executable="/usr/bin/true",home=str(self.home/".codex")))
            self.request("save",config=updated,confirmed=True)
            self.assertTrue(row()["pending"])
            folder=self.base/"files"
            folder.mkdir(mode=0o700)
            with (folder/(before["id"]+".lock")).open("w") as lock:
                fcntl.flock(lock,fcntl.LOCK_EX)
                error=self.request("apply",config=row()["config"],confirmed=True,fail=True)
                self.assertIn("已回退",error["error"])
            self.assertTrue(row()["pending"])
            with socket.create_connection(("127.0.0.1",int(edit["port"])),timeout=3):
                pass
            self.request("discard",config=row()["config"])
        finally:
            if row()["running"]:
                self.request("stop",config=row()["config"],confirmed=True)

    @unittest.skipUnless(os.environ.get("SUMMER_TEST_LAUNCHD"), "user launchd")
    def test_linked_files(self):
        edit = self.row()["config"]
        edit.update(id="",name="independent",revision="",full=False,port=str(port()),files=True,
            address=f"http://127.0.0.1:{port()}/api/v1",runtimeId=str(uuid4()),
            policy=dict(enterprise="tenant",owner="member",access="READ",roots=[str(self.roots[0])],
                        executable="/usr/bin/true",home=str(self.home/".codex")))
        def row():
            return next(r for r in self.request("list")["rows"] if r["config"]["name"]=="independent")
        self.request("save",config=edit,secret="t"*43,confirmed=True)
        self.request("start",config=row()["config"])
        try:
            self.assertEqual(row()["filesState"],"代理运行中")
            self.request("save",config=dict(row()["config"],files=False),confirmed=True)
            self.request("apply",config=row()["config"],confirmed=True)
            self.assertEqual(row()["filesState"],"未启用")
        finally:
            if row()["running"]:
                self.request("stop",config=row()["config"],confirmed=True)
        self.request("delete",config=row()["config"],confirmed=True)

    def test_modified_private_input_and_invalid_profile(self):
        edit = self.row()["config"]
        private(self.secret, {"token":"y"*43})
        self.request("save",config=dict(edit,name="edited"),fail=True)
        self.assertEqual(json.loads(self.file.read_text()),self.source)
        self.file.chmod(0o644)
        self.assertEqual(self.row()["state"],"配置错误")
        self.file.unlink()
        self.file.symlink_to(self.secret)
        self.assertEqual(self.row()["state"],"配置错误")

    def test_new_runtime_and_wrong_endpoint(self):
        address = "https://example.org/api/v1"
        config = dict(self.row()["config"],id="",revision="",port=str(port()),name="new",
                      address=address,full=False,mode="direct",runtimeId=str(uuid4()))
        self.request("validate",config=config,secret=self.token)
        self.assertFalse((self.base/"credentials").exists())
        for wrong in [address+"?key=unsafe",address.replace("https:","http:"),address+"/public/runtime-connections/test/check-in"]:
            self.request("save",config=dict(config,address=wrong),secret=self.token,fail=True)
        self.request("save",config=config,secret=self.token)
        row = next(r for r in self.request("list")["rows"] if r["config"]["name"]=="new")
        self.assertEqual(row["config"]["address"],address)
        profile=self.folder / (row["config"]["id"]+".json")
        self.assertNotIn(self.token,profile.read_text())
        self.assertIn("--direct",json.loads(profile.read_text())["args"])
        self.request("save",config=dict(row["config"],mode="sse"),fail=True)
        self.request("save",config=dict(config,name="duplicate",port=str(port())),secret=self.token,fail=True)

    def test_busy_forward_protected(self):
        import fcntl
        private(self.file.with_suffix(".status"), dict(pid=os.getpid(),state="在线",busy=True))
        folder = self.base / "network"
        folder.mkdir(mode=0o700)
        secret = self.home / "network-password"
        secret.write_text(self.token)
        secret.chmod(0o600)
        private(folder/"net.json",dict(name="shared",args=["--mode","client","--manage-listen",
            f"127.0.0.1:{port()}","--cache",str(folder/"net.cache"),"--password-file",str(secret)]))
        private(folder/"net.cache",dict(mode="client",state="READY",
            toml=f'[client.services.test]\nlocal_addr="127.0.0.1:{self.number}"'))
        private(folder/"net.status",dict(pid=os.getpid(),state="转发运行中"))
        with self.file.with_suffix(".lock").open("w") as a,(folder/"net.lock").open("w") as b:
            for f in (a,b):
                fcntl.flock(f,fcntl.LOCK_EX)
            rows = self.request("list")["rows"]
            self.assertTrue(rows[0]["busy"])
            failure=self.request("stop",config=rows[1]["config"],confirmed=True,fail=True)
            self.assertIn("关联运行时",failure["error"])

    def test_peer_shows_only_matched_tcp_targets_and_protects_busy_runtime(self):
        import fcntl
        folder = self.base / "network"
        folder.mkdir(mode=0o700)
        pair = uuid4()
        proof = "p_" + "3" * 64
        peer = dict(remoteUrl="wss://summer.example/message", purpose="demo", rules=[
            dict(name="runtime", protocol="tcp", port=str(self.number)),
            dict(name="other", protocol="tcp", port="8090"),
            dict(name="udp", protocol="udp", port="8091")])
        identity = private(self.home / "peer", dict(id=str(pair), name="desktop", proof=proof, peer=peer))
        profile = private(folder / (pair.hex + ".json"), dict(name="desktop", args=["--peer-file", str(identity)]))
        private(self.file.with_suffix(".status"), dict(pid=os.getpid(), state="在线", busy=True))
        with self.file.with_suffix(".lock").open("w") as a, profile.with_suffix(".lock").open("w") as b:
            for f in (a, b):
                fcntl.flock(f, fcntl.LOCK_EX)
            private(profile.with_suffix(".status"), dict(pid=os.getpid(), state="等待审批", activeRules=[]))
            row = self.request("list")["rows"][1]
            self.assertEqual(row["targets"], [])
            private(profile.with_suffix(".status"), dict(pid=os.getpid(), state="转发运行中", activeRules=["runtime", "udp"]))
            row = self.request("list")["rows"][1]
            self.assertNotIn(proof, str(row))
            self.assertEqual(row["targets"], [f"127.0.0.1:{self.number}"])
            self.assertIn("关联运行时", self.request("stop", config=row["config"], confirmed=True, fail=True)["error"])
