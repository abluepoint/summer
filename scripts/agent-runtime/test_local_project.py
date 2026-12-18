"""File claims use local Codex metadata and a runtime policy, never browser-supplied roots."""

import base64
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import Mock
from uuid import uuid4


worker = Path(__file__).resolve().parents[2] / "summer-manage-server/src/main/resources/development/local_project.py"
spec = importlib.util.spec_from_file_location("local_project", worker)
files = importlib.util.module_from_spec(spec)
spec.loader.exec_module(files)


class DynamicFilesTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.base = Path(scratch.name).resolve()
        self.root = self.base / "work" / "中文项目"
        self.root.mkdir(parents=True)
        home = self.base / "codex"
        home.mkdir()
        self.policy = dict(enterprise="tenant", owner="alice", access="WRITE", home=str(home),
                           executable=sys.executable, roots=[str(self.root.parent)])
        self.agent = files.CodexProjects(self.policy, [])
        self.runtime = str(uuid4())
        self.source = str(uuid4())
        self.agent.project = Mock(return_value={"id": self.source, "roots": [{"path": str(self.root)}]})
        self.hint = dict(id=self.source, directorySha256=self.digest(self.root), writable=True)
        self.command = dict(enterprise="tenant", runtime=self.runtime, project=str(uuid4()),
                            actor="alice", args={"codex": self.hint}, path=[], operation="list")

    @staticmethod
    def digest(path):
        return hashlib.sha256(str(path).encode()).hexdigest()

    def send(self, grants=None, **patch):
        message = {**self.command, **patch}
        return files.execute_claim(json.dumps(message), self.runtime, grants or {}, self.agent)

    def test_approved_project_requires_no_marker_or_saved_id_and_never_overwrites(self):
        self.assertEqual(self.send(project=self.source), {"value": []})
        text = "动态文件".encode()
        args = dict(codex=self.hint, content=base64.b64encode(text).decode())
        upload = dict(operation="add", path=["a.txt"], args=args)
        self.assertIn("value", self.send(**upload))
        self.assertEqual(self.send(**upload)["error"], "CONFLICT")
        self.assertEqual(self.send(operation="preview", path=["a.txt"])["value"]["text"], text.decode())
        read = self.send(operation="read", path=["a.txt"], args=dict(codex=self.hint, offset=0, maxBytes=4))
        self.assertEqual(base64.b64decode(read["value"]["content"]), text[:4])
        self.assertTrue(read["value"]["more"])
        self.assertFalse((self.root / files.MANIFEST).exists())

    def test_no_fallback_for_denied_actors_read_only_modes_or_forged_paths(self):
        for patch in (dict(actor="bob"), dict(enterprise="other"), dict(runtime=str(uuid4())),
                      dict(operation="create"), dict(args={}), dict(root=str(self.base))):
            self.assertIn("error", self.send(**patch))
        self.agent.access = "READ"
        self.assertEqual(self.send(operation="add")["error"], "ACCESS_DENIED")
        self.agent.access = "WRITE"
        self.hint["writable"] = False
        self.assertEqual(self.send(operation="add")["error"], "ACCESS_DENIED")
        self.agent.project.assert_not_called()
        self.assertEqual(self.send(), {"value": []})
        self.assertEqual(files.execute_claim(json.dumps(self.command), self.runtime, {})["error"], "ACCESS_DENIED")

    def test_rechecks_moved_removed_and_out_of_scope_projects(self):
        self.assertIn("value", self.send())
        for target in (self.root.parent / "moved", self.base / "work2", self.root / ".hidden"):
            target.mkdir()
            self.agent.project.return_value = dict(id=self.source, roots=[dict(path=str(target))])
            self.assertEqual(self.send()["error"], "ACCESS_DENIED")
            self.hint["directorySha256"] = self.digest(target)
            if target.name == "moved":
                self.assertIn("value", self.send())
            else:
                self.assertEqual(self.send()["error"], "ACCESS_DENIED")
        self.agent.project.side_effect = files.ProjectError("REFUSED", "removed")
        self.assertEqual(self.send()["error"], "REFUSED")

    def test_explicit_denial_or_overlapping_binding_takes_precedence(self):
        grant = dict(root=str(self.root), readers=set(), writers=set())
        for key in (self.command["project"], self.source, str(uuid4())):
            self.assertEqual(self.send({("tenant", key): grant})["error"], "ACCESS_DENIED")
        (self.root / files.MANIFEST).write_text(json.dumps(dict(runtime=self.runtime)))
        self.assertEqual(self.send()["error"], "REFUSED")

    def test_hidden_files_and_links_cannot_be_used_to_escape(self):
        outside = self.base / "outside.txt"
        outside.write_text("not shared")
        (self.root / "link.txt").symlink_to(outside)
        os.link(outside, self.root / "hard.txt")
        (self.root / ".private").write_text("hidden")
        self.assertEqual(self.send(), {"value": []})
        for name in ("link.txt", "hard.txt", ".private", "..", "/tmp"):
            self.assertIn("error", self.send(operation="preview", path=[name]))
        with self.assertRaises(ValueError):
            files.CodexProjects(self.policy, [str(self.root / "secret")])


if __name__ == "__main__":
    unittest.main()
