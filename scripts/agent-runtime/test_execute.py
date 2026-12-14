import fcntl
import io
import json
from pathlib import Path
import tempfile
from threading import Event
from types import SimpleNamespace
import unittest
from uuid import uuid4

from unittest.mock import patch

from rathole_bridge import Bridge, MAX_PACKETS
from execute import Connection, Worker, IMAGE_CHUNK, MAX_FRAME, read_commands, sample_suggestion, upload_events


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
