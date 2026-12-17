import base64
import fcntl
import io
import json
import sqlite3
from pathlib import Path
import tempfile
from threading import Event
from types import SimpleNamespace
import unittest
from uuid import uuid4

from unittest.mock import patch

from rathole_bridge import Bridge, MAX_PACKETS
from execute import Connection, Worker, TurnUpload, IMAGE_CHUNK, IMAGE_LIMIT, MAX_FRAME, read_commands, sample_suggestion, upload_events


class ImageInputTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        root = Path(directory.name).resolve()
        self.home = root / "codex"
        self.home.mkdir()
        self.worker = Worker("unused", self.home, [root], Event())
        self.channel = Connection(self.worker, "run")
        self.channel.pending[1] = "thread/resume"
        self.channel.filter({"id": 1, "result": {"thread": {"id": "thread", "cwd": str(root)}}})
        self.channel.process = SimpleNamespace(stdin=io.BytesIO())
        self.turn = {"threadId": "thread", "sandboxPolicy": {"type": "readOnly"},
                     "input": [{"type": "text", "text": "看图"}]}
        self.picture = b"\x89PNG\r\n\x1a\n" + b"x" * 32

    def tearDown(self):
        self.channel.process = None
        self.channel.close()

    def upload(self, data, channel=None, **changes):
        params = {"threadId": "thread", "index": 0, "offset": 0, "size": len(data),
                  "chunk": base64.b64encode(data).decode("ascii"), **changes}
        (channel or self.channel).send({"method": "summer/image/upload", "id": 6, "params": params})
        return self.worker.outbound.get_nowait()["frame"]

    def test_after_turn_requires_the_open_thread_success_and_matching_accepted_turn(self):
        scheduled = []
        self.worker.upload = SimpleNamespace(schedule=scheduled.append)

        def completed(thread, turn, status="completed"):
            self.channel.filter({"method": "turn/completed", "params": {
                "threadId": thread, "turn": {"id": turn, "status": status, "items": []}}})

        for turn, outcome in (("t1", "interrupted"), ("t2", "failed"), ("t3", "completed")):
            self.channel.send({"id": 9, "method": "turn/start", "params": self.turn})
            self.channel.filter({"id": 9, "result": {"turn": {"id": turn, "items": []}}})
            completed("other", turn)
            completed("thread", "other")
            completed("thread", turn, outcome)
            completed("thread", turn)
        self.assertEqual(scheduled, [str(self.home.parent)])

    def test_turn_sync_only_uses_explicit_upload_root_and_rejects_config_changes(self):
        import sys
        folder = self.home.parent / "source"
        folder.mkdir()
        config = self.home / "sync.json"
        config.write_text(json.dumps({"mode": "upload", "localDirectory": str(folder)}))
        config.chmod(0o600)
        with patch("execute.Thread.start"):
            job = TurnUpload([sys.executable, config], [folder])
        job.schedule(self.home)
        self.assertFalse(job.pending.is_set())
        job.schedule(folder)
        self.assertTrue(job.pending.is_set())
        with patch.object(job.pending, "wait", side_effect=[True, False]), patch("execute.subprocess.run") as invoke:
            job.run()
            self.assertEqual(invoke.call_args.args[0], (str(Path(sys.executable).resolve()), "sync", str(config)))
        config.write_text(json.dumps({"mode": "both", "localDirectory": str(folder)}))
        with patch.object(job.pending, "wait", side_effect=[True, False]), patch("execute.subprocess.run") as invoke:
            job.run()
            invoke.assert_not_called()
        with self.assertRaises(ValueError):
            TurnUpload([sys.executable, config], [folder])

    def test_complete_ordered_uploads_remain_readable_from_desktop_history(self):
        pic = self.picture + b"y" * (IMAGE_CHUNK + 20)
        split = IMAGE_CHUNK * 3 // 4
        first = self.upload(pic[:split], size=len(pic))
        self.assertEqual(first["result"], {"index": 0, "offset": split})
        start = {**self.turn, "summerImageCount": 2}
        self.assertFalse(self.channel.allowed("turn/start", self.turn))
        self.assertFalse(self.channel.allowed("turn/start", {**start, "summerImageCount": 1}))
        for change in ({"offset": split-1}, {"size": len(pic)+1}, {"index": 1}, {"threadId": "other"}):
            self.assertIn("error", self.upload(pic[split:], **{"offset": split, "size": len(pic), **change}))
        self.assertEqual(self.upload(pic[split:], offset=split, size=len(pic))["result"]["offset"], len(pic))
        self.assertFalse(self.channel.allowed("turn/start", start))
        self.assertIn("result", self.upload(b"GIF89a123", index=1))
        self.assertFalse(self.channel.allowed("turn/start", {**start, "sandboxPolicy": {"type": "dangerFullAccess"}}))
        other = Connection(self.worker, "other")
        self.assertIn("error", self.upload(pic[:10], channel=other))
        self.assertFalse(other.allowed("turn/start", start))
        self.channel.send({"id": 4, "method": "turn/start", "params": start})
        params = json.loads(self.channel.process.stdin.getvalue())["params"]
        self.assertNotIn("summerImageCount", params)
        self.assertEqual(params["input"][0], self.turn["input"][0])
        paths = [Path(item["path"]) for item in params["input"][1:] if item["type"] == "localImage"]
        self.assertEqual([path.read_bytes() for path in paths], [pic, b"GIF89a123"])
        self.assertEqual(paths[0].parent.stat().st_mode & 0o077, 0)
        self.assertFalse(self.channel.allowed("turn/start", start))
        self.channel.filter({"id": 4, "result": {"turn": {"id": "t"}}})
        self.channel.process = None
        self.channel.close()
        self.assertEqual([path.read_bytes() for path in paths], [pic, b"GIF89a123"])
        for path in paths:
            self.assertEqual(path.parent.parent, self.home / "summer-input-images" / "thread")
            self.assertEqual(path.stat().st_mode & 0o077, 0)

    def test_rejected_turn_discards_files_and_does_not_touch_previous_turn(self):
        first = self.upload(self.picture)
        self.assertIn("result", first)
        start = {"id": 4, "method": "turn/start", "params": {**self.turn, "summerImageCount": 1}}
        self.channel.send(start)
        original = Path(self.channel.input_images.paths[0])
        self.channel.process = None
        self.channel.close()  # Submission reached stdio, but the response was lost.
        self.channel = Connection(self.worker, "followup")
        self.channel.open_thread = "thread"
        self.channel.process = SimpleNamespace(stdin=io.BytesIO())
        self.assertIn("result", self.upload(self.picture + b"2"))
        self.channel.send(start)
        later = Path(self.channel.input_images.paths[0])
        self.assertNotEqual(original, later)
        self.channel.filter({"id": 4, "error": {"code": -32600}})
        self.channel.process = None
        self.channel.close()
        self.assertFalse(later.parent.exists())
        self.assertEqual(original.read_bytes(), self.picture)

    def test_never_persists_an_unsubmitted_batch(self):
        self.assertIn("result", self.upload(self.picture))
        path = Path(self.channel.input_images.paths[0])
        with patch.object(self.channel.process.stdin, "write", side_effect=BrokenPipeError):
            self.channel.send({"id": 4, "method": "turn/start", "params": {**self.turn, "summerImageCount": 1}})
        self.assertEqual(self.worker.outbound.get_nowait()["kind"], "closed")
        self.channel.process = None
        self.channel.close()
        self.assertFalse(path.parent.exists())

    def test_refuses_unsafe_storage_directories(self):
        root = self.home / "summer-input-images"
        root.mkdir(mode=0o700)
        (root / "thread").symlink_to(self.home.parent, target_is_directory=True)
        self.assertIn("error", self.upload(self.picture))
        self.channel.open_thread = "../outside"
        self.assertIn("error", self.upload(self.picture, threadId="../outside"))
        self.assertFalse((self.home / "outside").exists())

    def test_rejects_paths_external_urls_bad_data_and_overflows(self):
        for item in ({"type": "localImage", "path": "/etc/hosts"}, {"type": "image", "url": "https://example.org"}):
            self.assertFalse(self.channel.allowed("turn/start", {**self.turn, "input": [item]}))
        for change in ({"size": IMAGE_LIMIT+1}, {"index": 1}, {"path": "photo.png"}, {"offset": -1},
                       {"chunk": "bad!"}, {"chunk": "X" * (IMAGE_CHUNK+1)}, {"threadId": "other"}):
            self.assertIn("error", self.upload(self.picture, **change))
        self.assertIn("error", self.upload(b"not an image"))
        for i in range(8):
            self.assertIn("result", self.upload(self.picture, index=i))
        self.assertIn("error", self.upload(self.picture, index=8))
        self.assertEqual(self.channel.process.stdin.getvalue(), b"")

    def test_total_limit_and_partial_cleanup(self):
        with patch("execute.IMAGE_LIMIT", len(self.picture)):
            for i in range(2):
                self.assertIn("result", self.upload(self.picture, index=i))
            self.assertIn("error", self.upload(self.picture, index=2))
        self.assertIn("result", self.upload(self.picture, index=2, size=100))
        partial = Path(self.channel.input_images.current.name)
        self.channel.process = None
        self.channel.close()
        self.assertFalse(partial.parent.exists())

    def test_history_and_live_events_never_echo_image_bytes_or_paths(self):
        content = [{"type": "localImage", "path": "/private/input.png"}, {"type": "image", "url": "data:..."}]
        item = {"type": "userMessage", "content": self.turn["input"] + content}
        self.channel.pending[3] = "thread/turns/list"
        for frame in ({"id": 3, "result": {"data": [{"items": [item]}]}},
                      {"method": "item/completed", "params": {"item": item}}):
            result = self.channel.filter(json.loads(json.dumps(frame)))
            self.assertNotIn("path", json.dumps(result))
            self.assertNotIn("url", json.dumps(result))
            self.assertIn("看图", json.dumps(result, ensure_ascii=False))


class ExecuteTest(unittest.TestCase):
    def test_fork_only_uses_the_admitted_source_without_path_or_policy_overrides(self):
        root = Path.cwd()
        worker = Worker("unused", root, [root], Event())
        channel = Connection(worker, "branch")
        source = str(uuid4())
        params = {"threadId": source, "lastTurnId": str(uuid4()), "cwd": str(root),
                  "excludeTurns": True, "deferGoalContinuation": True}
        self.assertFalse(channel.allowed("thread/fork", params))
        worker.threads[source] = str(root)
        self.assertTrue(channel.allowed("thread/fork", params))
        for override in ({"path": str(root.parent)}, {"cwd": str(root.parent)}, {"cwd": None},
                         {"lastTurnId": "invalid"}, {"threadId": str(uuid4())}, {"config": {}},
                         {"deferGoalContinuation": False}, {"sandbox": "danger-full-access"}):
            self.assertFalse(channel.allowed("thread/fork", {**params, **override}))
        channel.pending[1] = "thread/fork"
        result = {"thread": {"cwd": str(root.parent), "id": str(uuid4())}}
        self.assertIn("error", channel.filter({"id": 1, "result": result}))
        child = str(uuid4())
        channel.pending[2] = "thread/fork"
        channel.filter({"id": 2, "result": {"thread": {"id": child, "cwd": str(root)}}})
        self.assertFalse(channel.allowed("thread/name/set", {"threadId": source, "name": "不可改"}))
        channel.process = SimpleNamespace(stdin=io.BytesIO())
        name = {"threadId": child, "name": "分支 · 测试"}
        channel.send({"id": 3, "method": "thread/name/set", "params": name})
        self.assertEqual(json.loads(channel.process.stdin.getvalue())["params"], name)
        self.assertFalse(channel.allowed("thread/name/set", name))

    def test_writer_busy_requires_a_live_lock_and_an_admitted_thread(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            worker = Worker("unused", root, [root], Event())
            channel = Connection(worker, "history")
            thread = str(uuid4())
            path = root / "thread-writer-locks" / (thread + ".lock")
            path.parent.mkdir()

            def busy():
                channel.pending[1] = "thread/list"
                rows = [{"id": thread, "cwd": str(root)}, {"id": "outside", "cwd": str(root.parent)}]
                filtered = channel.filter({"id": 1, "result": {"data": rows}})["result"]["data"]
                self.assertEqual(len(filtered), 1)
                return filtered[0]["summerWriterBusy"]

            self.assertFalse(busy())
            self.assertFalse(path.exists())
            with path.open("xb") as lock:
                fcntl.flock(lock, fcntl.LOCK_EX)
                self.assertTrue(busy())
                self.assertEqual(worker.activity(), [])
                channel.send({"method": "summer/suggest", "id": 2,
                              "params": {"threadId": thread, "expectedTurnId": "turn"}})
                self.assertEqual(worker.outbound.get_nowait()["frame"]["result"], {})
                self.assertIsNone(channel.process)
                worker.sampling.add(thread)
                self.assertFalse(busy())
                worker.sampling.clear()
                self.assertTrue(busy())
            self.assertTrue(path.exists())
            self.assertFalse(busy())

    def test_image_data_does_not_break_steps_or_the_next_event(self):
        worker = Worker("unused", Path.cwd(), [Path.cwd()], Event())
        channel = Connection(worker, "steps")
        channel.pending[10] = "thread/items/list"
        image = {"type": "imageGeneration", "id": "image", "status": "completed", "result": "A" * 2494700}
        command = {"type": "commandExecution", "id": "cmd", "status": "completed"}
        frames = [
            {"id": 10, "result": {"data": [{"item": image}, {"item": command}], "nextCursor": "next"}},
            {"method": "item/completed", "params": {"item": image}},
            {"method": "turn/completed", "params": {"turn": {"items": [image, command]}}},
            {"method": "item/agentMessage/delta", "params": {"delta": "next"}},
        ]
        channel.process = SimpleNamespace(stdout=io.BytesIO(b"".join(json.dumps(f).encode() + b"\n" for f in frames)))
        channel.read()
        image.pop("result")
        for frame in frames:
            self.assertEqual(worker.outbound.get_nowait(), {"channel": "steps", "kind": "frame", "frame": frame})
        self.assertEqual(worker.outbound.get_nowait(), {"channel": "steps", "kind": "closed"})
        self.assertFalse(worker.stop.is_set())

    def test_image_download_is_scoped_to_one_item_and_one_channel(self):
        root = Path.cwd()
        worker = Worker("unused", root, [root], Event())
        channel = Connection(worker, "images")
        channel.process = SimpleNamespace(stdin=io.BytesIO())
        thread, turn, image = str(uuid4()), str(uuid4()), "exec-" + str(uuid4())
        params = {"threadId": thread, "turnId": turn, "itemIds": [image]}
        self.assertFalse(channel.allowed("thread/items/read", params))
        worker.threads[thread] = str(root)
        for override in ({"path": "/other"}, {"itemIds": [image, "other"]}, {"itemIds": []}):
            self.assertFalse(channel.allowed("thread/items/read", {**params, **override}))
        data = "A" * (2 * IMAGE_CHUNK) + "done"
        item = {"type": "imageGeneration", "id": image, "result": data,
                "status": "completed", "savedPath": "/never/forward"}

        def read(entry):
            channel.send({"id": 1, "method": "thread/items/read", "params": params})
            return channel.filter({"id": 1, "result": {"data": [entry]}})["result"]

        def more(connection, offset):
            connection.send({"id": 2, "method": "summer/image/next", "params": {"offset": offset}})
            return worker.outbound.get_nowait()["frame"]

        for override in ({"type": "commandExecution"}, {"status": "failed"}, {"id": "other"}):
            self.assertEqual(read({"turnId": turn, "item": {**item, **override}}), {"data": []})
        self.assertEqual(read({"turnId": "other", "item": item}), {"data": []})
        result = read({"turnId": turn, "item": item})
        self.assertLess(len(json.dumps(result)), MAX_FRAME)
        self.assertEqual(result["length"], len(data))
        self.assertNotIn("savedPath", result["data"][0]["item"])
        received = result["data"][0]["item"]["result"]
        self.assertIn("error", more(Connection(worker, "other"), len(received)))
        self.assertIn("error", more(channel, len(received) + 1))
        while len(received) < len(data):
            received += more(channel, len(received))["result"]["chunk"]
        self.assertEqual(received, data)
        self.assertIsNone(channel.image)
        self.assertIn("error", more(channel, len(received)))

    def test_oversized_non_image_response_stays_within_the_wire_limit(self):
        worker = Worker("unused", Path.cwd(), [Path.cwd()], Event())
        channel = Connection(worker, "query")
        channel.pending[1] = "thread/read"
        data = {"id": 1, "result": {"thread": {"id": "t", "cwd": str(Path.cwd()), "name": "A" * 2200000}}}
        channel.process = SimpleNamespace(stdout=io.BytesIO(json.dumps(data).encode() + b"\n"))
        channel.read()
        self.assertEqual(worker.outbound.get_nowait(), {"channel": "query", "kind": "closed"})
        self.assertFalse(worker.stop.is_set())

    def test_import_catalog_keeps_project_names_without_exposing_unapproved_roots(self):
        root = Path.cwd()
        worker = Worker("unused", root, [root], Event())
        channel = Connection(worker, "projects")
        for catalog in (False, True):
            with patch.object(channel, "start", side_effect=OSError):
                channel.send({"id": 1, "method": "project/list", "params": {"summerCatalog": catalog}})
            result = channel.filter({"id": 1, "result": {"data": [
                {"id": "a", "name": "A", "roots": [{"path": str(root)}, {"path": str(root.parent)}]},
                {"id": "b", "name": "B", "metadata": {"path": str(root.parent)}, "roots": [{"path": str(root.parent)}]},
            ], "nextCursor": "more"}})["result"]
            self.assertEqual(result["nextCursor"], "more")
            expected = [{"id": "a", "name": "A", "roots": [{"path": str(root)}]}]
            if catalog:
                expected.append({"id": "b", "name": "B", "roots": []})
            self.assertEqual(result["data"], expected)

    def test_project_pins_use_local_aliases_and_only_annotate_allowed_roots(self):
        with tempfile.TemporaryDirectory() as directory:
            home = Path(directory).resolve()
            channel = Connection(Worker("unused", home, [home], Event()), "pins")

            def projects(method="project/list"):
                channel.pending[1] = method
                return channel.filter({"id": 1, "result": {"data": [
                    {"id": "a", "name": "A", "roots": [{"path": str(home)}]},
                    {"id": "b", "name": "B", "roots": [{"path": str(home.parent)}]},
                ]}})["result"]["data"]

            self.assertNotIn("summerPinPosition", projects()[0])
            db = sqlite3.connect(home / ".codex-global-state.sqlite")
            self.addCleanup(db.close)
            with db:
                db.execute("CREATE TABLE settings(scope TEXT, key TEXT, value TEXT, PRIMARY KEY(scope,key))")
                db.executemany("INSERT INTO settings VALUES ('global', ?, ?)", [
                    ("pinned-project-ids", json.dumps(["b", "legacy"])),
                    ("app-server-project-id-by-legacy-project-id-by-host", json.dumps({
                        "local:" + str(home): {"legacy": "a"}, "local:/other": {"legacy": "b"}}))])
            self.assertEqual(projects(), [{"id": "a", "name": "A", "roots": [{"path": str(home)}],
                                           "summerPinPosition": 1}])
            self.assertTrue(all("summerPinPosition" not in row for row in projects("summer/catalog")))
            def pin(project, value):
                channel.send({"id": 3, "method": "summer/projectPin", "params": {"projectId": project, "pinned": value}})
                return channel.worker.outbound.get_nowait()["frame"]

            self.assertIn("error", pin("b", False))
            self.assertIn("error", pin("a", "false"))
            self.assertEqual(pin("a", False)["result"], {"pinned": False})
            self.assertNotIn("summerPinPosition", projects()[0])
            for _ in range(2):
                self.assertEqual(pin("a", True)["result"], {"pinned": True})
            self.assertEqual(projects()[0]["summerPinPosition"], 0)
            self.assertEqual(json.loads(db.execute("SELECT value FROM settings WHERE key='pinned-project-ids'").fetchone()[0]),
                             ["legacy", "b"])
            with db:
                db.execute("UPDATE settings SET value='invalid'")
            self.assertNotIn("summerPinPosition", projects()[0])
            self.assertIn("error", pin("a", True))

    def test_read_receipts_are_scoped_to_admitted_threads_and_exactly_seen_revision(self):
        home = Path.cwd()
        channel = Connection(Worker("unused", home, [home], Event()), "receipts")
        allowed = {"id": "a", "cwd": str(home)}
        receipt = {"firstUnread": {"type": "threadStart"}, "revision": "rev1"}
        channel.pending[1] = "thread/list"
        page = channel.filter({"id": 1, "result": {"data": [allowed, {"id": "b", "cwd": str(home.parent)}],
                                                     "readStates": {"a": receipt, "b": receipt}}})
        self.assertEqual(page["result"]["readStates"], {"a": receipt})
        method = "thread/readState/update"
        params = {"threadId": "a", "expectedRevision": "rev1", "operation": {"type": "read"}}
        self.assertFalse(channel.allowed(method, params))
        channel.pending[2] = "thread/read"
        channel.filter({"id": 2, "result": {"thread": allowed, "readState": receipt}})
        self.assertTrue(channel.allowed(method, params))
        for change in ({"expectedRevision": "rev2"}, {"threadId": "b"}, {"operation": {"type": "unread"}}, {"extra": True}):
            self.assertFalse(channel.allowed(method, {**params, **change}))

    def test_scoped_suggestions_use_local_settings_and_require_the_exact_turn(self):
        root = Path.cwd()
        worker = Worker("unused", root, [root], Event())
        channel = Connection(worker, "suggestion")
        channel.send({"id": 1, "method": "summer/suggest",
                      "params": {"threadId": "unknown", "expectedTurnId": "turn"}})
        self.assertIn("error", worker.outbound.get_nowait()["frame"])
        self.assertIsNone(channel.process)
        for method in ("getAuthStatus", "account/read", "thread/sample"):
            self.assertFalse(channel.allowed(method, {}))

        def call(method, params):
            if method == "account/read":
                return {"account": {"type": "chatgpt"}}
            if method == "getAuthStatus":
                return {"authMethod": "chatgpt", "authToken": "local-only"}
            if method == "thread/resume":
                return {"thread": {"id": "thread", "cwd": str(root)}, "model": "model"}
            self.assertEqual(method, "thread/sample")
            self.assertTrue(params["disableMcp"])
            self.assertEqual(params["prompt"], "configured")
            return {"sourceTurnId": "turn", "text": '{"suggestion":"继续"}', "extra": "not forwarded"}

        config = {"is_enabled": True, "prompt": "fallback", "prompt_with_schema": "configured"}
        with patch("execute.prediction_settings", return_value=config):
            self.assertEqual(sample_suggestion(call, "thread", "turn", str(root)),
                             {"sourceTurnId": "turn", "text": '{"suggestion":"继续"}'})
            self.assertEqual(sample_suggestion(call, "thread", "other", str(root)), {})
            config["unsupported_models"] = ["model"]
            self.assertEqual(sample_suggestion(call, "thread", "turn", str(root)), {})

    def test_bridge_splits_large_batches_without_losing_the_next_packet(self):
        root = Path.cwd()
        bridge = Bridge("unused", root, [root], "key", "token")
        for i in range(40):
            bridge.worker.push("one", "frame", {"id": i, "text": "测试" * (30 if i == 32 else 1)})
        bridge.collect_batch()
        self.assertEqual(len(bridge.pending), MAX_PACKETS)
        ids = [json.loads(packet)["frame"]["id"] for packet in bridge.pending]
        with patch("rathole_bridge.MAX_BATCH_BYTES", 300):
            while len(ids) < 40:
                bridge.pending.clear()
                bridge.collect_batch()
                self.assertLessEqual(len(b",".join(bridge.pending)), 300)
                ids.extend(json.loads(packet)["frame"]["id"] for packet in bridge.pending)
        self.assertEqual(ids, list(range(40)))
        bridge.close()

    def test_project_folders_only_lists_real_visible_children_of_selected_workspace(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            workspace = root / "workspace"
            workspace.mkdir()
            (workspace / "子目录").mkdir()
            (workspace / ".hidden").mkdir()
            (workspace / "link").symlink_to(root, target_is_directory=True)
            (workspace / "file").touch()
            worker = Worker("unused", root, [root], Event())
            channel = Connection(worker, "folders")
            for path, expected in [
                (workspace, {"valid": True, "folders": ["子目录"]}),
                (root, {"valid": False}),
                (workspace / ".hidden", {"valid": False}),
                (workspace / "link", {"valid": False}),
                (workspace / "file", {"valid": False}),
            ]:
                channel.send({"id": 1, "method": "summer/projectFolders", "params": {
                    "root": str(workspace), "path": str(path), "listChildren": True,
                }})
                self.assertEqual({"id": 1, "result": expected}, worker.outbound.get_nowait()["frame"])
            self.assertIsNone(channel.process)

    def test_activity_query_does_not_start_a_codex_subprocess(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            worker = Worker(str(root / "nonexistent-codex"), root, [root], Event())
            try:
                worker.work({"channel": "activity", "kind": "open"})
                worker.work({"channel": "activity", "kind": "frame",
                             "frame": {"id": 1, "method": "summer/activeThreads", "params": {}}})
                reply = worker.outbound.get_nowait()
                self.assertEqual({"id": 1, "result": {"ids": []}}, reply["frame"])
                self.assertIsNone(worker.channels["activity"].process)
            finally:
                worker.close()

    def test_full_access_requires_bridge_opt_in_and_an_explicit_policy(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            for enabled in (False, True):
                worker = Worker("codex", root, [root], Event(), allow_full_access=enabled)
                worker.threads["thread"] = root
                channel = Connection(worker, "test")
                thread = {"cwd": str(root), "sandbox": "danger-full-access", "approvalPolicy": "never"}
                turn = {"threadId": "thread", "sandboxPolicy": {"type": "dangerFullAccess"},
                        "approvalPolicy": "never", "input": []}
                self.assertEqual(enabled, channel.allowed("thread/start", thread))
                self.assertEqual(enabled, channel.allowed("turn/start", turn))
                self.assertFalse(channel.allowed("thread/start", {**thread, "approvalPolicy": "on-request"}))
                self.assertFalse(channel.allowed("turn/start", {**turn, "approvalPolicy": "on-request"}))
                self.assertFalse(channel.allowed("turn/start", {**turn, "threadId": "another-thread"}))

    def test_replayed_turn_starts_once_and_lost_post_response_retries_same_batch(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            executable = root / "fake-codex"
            executable.write_text(
                "#!/usr/bin/env python3\n"
                "import json, pathlib, sys\n"
                "for line in sys.stdin:\n"
                "    frame = json.loads(line)\n"
                "    with pathlib.Path('turns').open('a') as output:\n"
                "        print(frame['method'], file=output)\n"
                "    print(json.dumps({'id': frame['id'], 'result': {}}), flush=True)\n",
                encoding="utf-8",
            )
            executable.chmod(0o700)
            report_stop = Event()
            worker = Worker(str(executable), root, [root], Event())
            worker.threads["thread"] = root
            start = {"channel": "channel", "kind": "frame", "frame": {
                "id": 1, "method": "turn/start", "params": {
                    "threadId": "thread", "sandboxPolicy": {"type": "readOnly"}, "input": [],
                },
            }}
            commands = (
                'id: 1\ndata: {"channel":"channel","kind":"open"}\n\n'
                f"id: 2\ndata: {json.dumps(start)}\n\n"
            ).encode()
            try:
                for _ in range(2):
                    with self.assertRaises(OSError):
                        read_commands(io.BytesIO(commands), worker, report_stop)
                self.assertEqual(2, worker.command_ack)
                batches = []

                class DropResponseOnce:
                    def open(self, request, timeout):
                        batches.append(json.loads(request.data))
                        if len(batches) == 1:
                            raise OSError("response lost")
                        report_stop.set()
                        return io.BytesIO(b"1")

                # Confirm the stdio response is present before dropping the POST response.
                worker.outbound.put(worker.outbound.get(timeout=5))
                upload_events("https://example.invalid/events", {}, "client", "session",
                              worker, DropResponseOnce(), report_stop, Event())
                self.assertEqual(["turn/start"], (root / "turns").read_text().splitlines())
                self.assertEqual(2, len(batches))
                self.assertEqual(batches[0], batches[1])
                self.assertEqual(2, batches[1]["commandAck"])
                self.assertEqual(1, len(batches[1]["packets"]))
            finally:
                worker.close()


if __name__ == "__main__":
    unittest.main()
