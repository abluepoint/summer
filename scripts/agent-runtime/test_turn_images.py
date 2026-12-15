import base64
import hashlib
import io
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Event
from time import time
from types import SimpleNamespace
import unittest
from uuid import uuid4

from execute import Connection, Worker, IMAGE_CHUNK
from turn_images import MAX_BYTES, screenshot


def image_id(link):
    return "shot-" + hashlib.sha256(link.encode()).hexdigest()


class TurnImageTest(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve() / "project"
        self.root.mkdir()
        self.png = b"\x89PNG\r\n\x1a\n" + b"a" * 48
        self.file = self.root / "mobile.png"
        self.file.write_bytes(self.png)
        self.turn = {"id": str(uuid4()), "startedAt": int(time()) - 1, "completedAt": int(time()) + 1,
                     "status": "completed", "items": [{"type": "agentMessage", "phase": "final_answer",
                                                      "text": "[查看移动端效果](mobile.png)"}]}

    def output(self, link, text=None):
        self.turn["items"][0]["text"] = text or f"[查看]({link})"
        return screenshot(self.root, self.turn, image_id(link))

    def test_matches_named_output_not_position(self):
        other = self.root / "中文 图片(2).png"
        other.write_bytes(self.png + b"other")
        text = f"[查看桌面效果](<{other}>) · ![查看移动端效果](mobile.png)"
        self.assertEqual(self.output(str(other), text), other.read_bytes())
        self.assertEqual(self.output(self.file.name, text), self.png)
        self.assertEqual(self.output(other.name, "[效果](中文%20图片(2).png)"), other.read_bytes())
        self.assertEqual(self.output(self.file.as_uri()), self.png)
        self.assertIsNone(self.output("mobile.png", "[外链](https://example.org/mobile.png)"))

    def test_requires_verified_final_output_and_time(self):
        for text in ("mobile.png", "'[截图](other.png)'", "\x60[示例](mobile.png)\x60",
                     "~~~md\n[示例](mobile.png)\n~~~", r"\[示例](mobile.png)"):
            self.assertIsNone(self.output("mobile.png", text))
        self.output("mobile.png")
        for overrides in ({"type": "userMessage"}, {"type": "commandExecution"}, {"phase": "commentary"},
                          {"moderation": {"display": {"mode": "hide"}}}):
            turn = {**self.turn, "items": [{**self.turn["items"][0], **overrides}]}
            self.assertIsNone(screenshot(self.root, turn, image_id("mobile.png")))
        for overrides in ({"status": "failed"}, {"status": "inProgress"}, {"startedAt": None},
                          {"completedAt": None}, {"startedAt": 1, "completedAt": 2}):
            self.assertIsNone(screenshot(self.root, {**self.turn, **overrides}, image_id("mobile.png")))
        os.utime(self.file, (1, 1))
        self.assertIsNone(self.output("mobile.png"))

    def test_rejects_redirects_special_files_hidden_paths_and_invalid_images(self):
        outside = self.root.parent / "outside.png"
        outside.write_bytes(self.png)
        (self.root / "link.png").symlink_to(outside)
        (self.root / "folder").symlink_to(self.root.parent)
        (self.root / ".hidden.png").write_bytes(self.png)
        os.link(outside, self.root / "hard.png")
        os.mkfifo(self.root / "pipe.png")
        for link in (str(outside), "../outside.png", "link.png", "folder/outside.png",
                     ".hidden.png", "hard.png", "pipe.png", "file://" + str(outside)):
            self.assertIsNone(self.output(link), link)
        self.file.write_bytes(b"not a picture")
        self.assertIsNone(self.output("mobile.png"))
        with self.file.open("wb") as f:
            f.write(self.png)
            f.truncate(MAX_BYTES + 1)
        self.assertIsNone(self.output("mobile.png"))

    def test_connector_binds_history_to_channel_and_returns_only_image_chunks(self):
        thread = str(uuid4())
        worker = Worker("unused", self.root.parent, [self.root], Event())
        channel = Connection(worker, "read")
        channel.process = SimpleNamespace(stdin=io.BytesIO())
        params = {"threadId": thread, "turnId": self.turn["id"], "imageId": image_id("mobile.png")}
        method = "summer/image/screenshot"
        self.assertFalse(channel.allowed(method, params))
        channel.pending[1] = "thread/read"
        channel.filter({"id": 1, "result": {"thread": {"id": thread, "cwd": str(self.root)}}})
        for overrides in ({"path": "mobile.png"}, {"threadId": "other"}, {"imageId": "mobile.png"},
                          {"turnId": ""}, {"cursor": 2}):
            self.assertFalse(channel.allowed(method, {**params, **overrides}))
        self.assertFalse(Connection(worker, "other").allowed(method, params))

        def page(data, **extra):
            channel.send({"id": 2, "method": method, "params": params})
            request = json.loads(channel.process.stdin.getvalue().splitlines()[-1])
            self.assertEqual(request["method"], "thread/turns/list")
            self.assertEqual(request["params"]["threadId"], thread)
            self.assertNotIn("imageId", request["params"])
            return channel.filter({"id": 2, "result": {"data": data, **extra}})["result"]

        self.assertEqual(page([{**self.turn, "id": "wrong"}], nextCursor="next"), {"nextCursor": "next"})
        self.assertEqual(page([{**self.turn, "status": "failed"}]), {})
        self.file.write_bytes(self.png + bytes(IMAGE_CHUNK))
        data = page([self.turn])
        self.assertEqual(set(data), {"turnId", "imageId", "length", "chunk"})
        self.assertEqual(data["turnId"], params["turnId"])
        self.assertEqual(data["imageId"], params["imageId"])
        channel.send({"id": 3, "method": "summer/image/next", "params": {"offset": IMAGE_CHUNK}})
        rest = worker.outbound.get_nowait()["frame"]["result"]["chunk"]
        self.assertEqual(base64.b64decode(data["chunk"] + rest), self.file.read_bytes())
        self.assertIsNone(channel.image)
        worker.roots = ()
        self.assertEqual(page([self.turn]), {})
