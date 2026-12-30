"""Test local helper via the same bounded stdin/stdout protocol the JVM uses."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest
from urllib.parse import quote

HELPER=Path(os.environ.get('SUMMER_RUNTIME_HELPER',Path(__file__).resolve().parents[1]/'target/debug/summer-runtime-helper'))


class OutputTest(unittest.TestCase):
    def setUp(self):
        directory=tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root=Path(directory.name).resolve()/'project'
        self.root.mkdir()
        self.data=b'\x89PNG\r\n\x1a\n'+bytes(64)
        self.output=self.root/'screen.png'
        self.output.write_bytes(self.data)
        now=int(time.time())
        self.turn=dict(startedAt=now-2,completedAt=now+1,status="completed")

    def screenshot(self,path="screen.png",text=None,**fields):
        item=dict(type="agentMessage",phase="final_answer",text=text or f"[查看](<{path}>)")
        item.update(fields)
        payload=dict(root=str(self.root),turn=dict(self.turn,items=[item]),
                     imageId='shot-'+hashlib.sha256(path.encode()).hexdigest())
        return subprocess.run([HELPER,"turn-output"],input=json.dumps(payload).encode(),
                              env=dict(os.environ,PATH="/nonexistent"),capture_output=True,check=True,timeout=6).stdout

    def test_valid_links(self):
        alt=self.root/"中文 (2).png"
        alt.write_bytes(self.data)
        self.assertEqual(self.screenshot(),self.data)
        self.assertEqual(self.screenshot(alt.name,f"![图]({quote(alt.name)})"),self.data)
        self.assertEqual(self.screenshot(self.output.as_uri()),self.data)
        self.assertEqual(self.screenshot("sandbox:"+str(self.output)),self.data)

    def test_published_image_outside_workspace_is_bound_to_the_answer(self):
        other = self.root.parent / "other directory"
        other.mkdir()
        photo = other / "效果图.png"
        photo.write_bytes(self.data)
        link = str(photo)
        self.assertEqual(self.screenshot(link, f"![图]({quote(link)})"), self.data)
        self.assertEqual(self.screenshot("file://" + link), self.data)
        self.assertFalse(self.screenshot(link, "![图](screen.png)"))
        self.assertFalse(self.screenshot(link, phase="commentary"))
        self.assertFalse(self.screenshot(link, type="userMessage"))
        self.assertFalse(self.screenshot(str(self.root / ".." / other.name / photo.name)))
        symlink = other / "shortcut.png"
        symlink.symlink_to(photo)
        self.assertFalse(self.screenshot(str(symlink)))
        document = other / "private.txt"
        document.write_text("private")
        payload = dict(root=str(self.root), turn=dict(self.turn, items=[
            dict(type="agentMessage", phase="final_answer", text=f"[file](<{document}>)")
        ]), fileId="file-" + hashlib.sha256(str(document).encode()).hexdigest())
        result = subprocess.run([HELPER, "turn-output"], input=json.dumps(payload).encode(),
                                capture_output=True, check=True, timeout=6)
        self.assertEqual(json.loads(result.stdout), {})
        photo.write_bytes(b"not an image")
        self.assertFalse(self.screenshot(link))

    @unittest.skipUnless(sys.platform == "darwin", "macOS file attributes")
    def test_opening_a_mac_document_may_change_metadata_but_not_content(self):
        end = int(self.output.stat().st_mtime)
        self.turn["completedAt"] = end
        time.sleep(max(0, end + 1.05 - time.time()))
        subprocess.run(["/usr/bin/xattr", "-w", "test.summer.opened", "1", self.output], check=True)
        self.assertGreater(int(self.output.stat().st_ctime), end)
        self.assertEqual(self.screenshot(), self.data)
        self.output.write_bytes(self.data + b"edited")
        self.assertFalse(self.screenshot())
        newer = self.root / "replaced.png"
        newer.write_bytes(self.data)
        os.utime(newer, (end, end))
        self.assertFalse(self.screenshot(newer.name))

    def test_answer_and_time_scope(self):
        for patch in [dict(type="userMessage"),dict(phase="commentary"),dict(moderation={"display":{"mode":"hide"}})]:
            self.assertFalse(self.screenshot(**patch))
        link="[demo](screen.png)"
        for text in ['screen.png', chr(96)+link+chr(96),"~~~\n"+link+"\n~~~","    "+link,"\\"+link]:
            self.assertFalse(self.screenshot(text=text))
        os.utime(self.output,(1,1))
        self.assertFalse(self.screenshot())

    def test_no_escape_and_no_special_files(self):
        outside=self.root.parent/"other.png"
        outside.write_bytes(self.data)
        (self.root/"dir").symlink_to(self.root.parent)
        (self.root/"link.png").symlink_to(outside)
        os.link(outside,self.root/"hard.png")
        os.mkfifo(self.root/"pipe.png")
        for path in ["../other.png",outside.as_uri(),"link.png","hard.png","dir/other.png","pipe.png"]:
            self.assertFalse(self.screenshot(path))
        with self.output.open("ab") as out:out.truncate(12*1024*1024+1)
        self.assertFalse(self.screenshot())
