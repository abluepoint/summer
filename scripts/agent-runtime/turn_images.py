"""Read an output published by a completed Codex turn, on the machine that ran it."""
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import sys
from urllib.parse import unquote

# The same limit as a 16 MiB Base64 image in the existing download protocol.
MAX_BYTES = 12 * 1024 * 1024
FILE_LIMIT = 100 * 1024 * 1024
FILE_CHUNK = 768 * 1024  # Exactly 1 MiB when Base64-encoded.
IMAGE = re.compile(r"\.(?:png|jpe?g|webp|gif)$", re.I)
DOCUMENT = re.compile(r"\.(?:zip|txt|svg|drawio|docx?|xlsx?|pptx?|pdf|md|markdown|html?)$", re.I)
DIRECTORY = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
# Only inline Markdown destinations. Never interpret a bare filename, a URL in
# the user's prompt or text inside a fenced/inline code example as an output.
LINK = re.compile(r'(?<!\\)\[[^\]\n]{0,512}\]\(\s*(?:<([^<>\n]{1,4096})>|'
                  r'((?:[^\s()<>\\]|\([^\s()]{1,256}\)){1,4096}))'
                  r'(?:[ \t]+(?:"[^"\n]*"|\'[^\'\n]*\'))?\s*\)')
FENCE = re.compile(r' {0,3}(`{3,}|~{3,})')


def image_format(data):
    if data.startswith(b"\x89PNG\r\n\x1a\n"):
        return "png"
    if data.startswith(b"\xff\xd8\xff"):
        return "jpeg"
    if data.startswith((b"GIF87a", b"GIF89a")):
        return "gif"
    if data.startswith(b"RIFF") and data[8:12] == b"WEBP":
        return "webp"
    return None


def destinations(text, suffix=IMAGE):
    fence = None
    for line in text.splitlines():
        if fence:
            if re.fullmatch(r" {0,3}" + fence[0] + "{" + str(len(fence)) + r",}\s*", line):
                fence = None
            continue
        match = FENCE.match(line)
        if match:
            fence = match[1]
            continue
        if line.startswith(("    ", "\t")):
            continue
        line = re.sub(r'(\x60+)[^\x60]*?\1', '', line)
        for match in LINK.finditer(line):
            raw = (match[1] or match[2]).split("#", 1)[0].split("?", 1)[0]
            try:
                link = unquote(raw, errors="strict")
            except UnicodeError:
                continue
            if suffix.search(link):
                yield link


def open_output(root, link, start, end, limit):
    if link.startswith("file:///"):
        link = link[7:]
    elif link.startswith("sandbox:/"):
        link = link[8:]
    if (not root.is_absolute() or root == Path("/") or link.startswith("//")
            or re.search(r'[\x00-\x1f\x7f\\:]', link)):
        return
    path = Path(link)
    relative = path.relative_to(root) if path.is_absolute() else path
    if not relative.parts or any(part.startswith(".") for part in relative.parts):
        return
    # Anchor every lookup to the opened parent, including the workspace itself.
    fd = os.open(root.anchor, DIRECTORY)
    try:
        for part in (*root.parts[1:], *relative.parts[:-1]):
            child = os.open(part, DIRECTORY, dir_fd=fd)
            os.close(fd)
            fd = child
        file = os.open(relative.name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd)
    finally:
        os.close(fd)
    stream = os.fdopen(file, "rb")
    try:
        info = os.fstat(file)
        # Codex times have second precision. Refuse pre-existing and replaced files.
        if (not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or info.st_size <= 0
                or not start <= info.st_mtime < end + 1 or not start <= info.st_ctime < end + 1):
            raise ValueError("Not a turn output")
        if info.st_size > limit:
            raise OverflowError("Output exceeds size limit")
        return Output(stream, relative.name, info)
    except BaseException:
        stream.close()
        raise


class Output:
    def __init__(self, stream, name, info):
        self.stream = stream
        self.name = name
        self.info = info

    def read(self, size):
        data = self.stream.read(size)
        after = os.fstat(self.stream.fileno())
        if (len(data) != size or after.st_size != self.info.st_size
                or after.st_ctime_ns != self.info.st_ctime_ns or after.st_mtime_ns != self.info.st_mtime_ns):
            raise ValueError("Output changed")
        return data

    def chunk(self, offset):
        if type(offset) is not int or offset != self.stream.tell() or not 0 <= offset < self.info.st_size:
            raise ValueError("Unexpected file offset")
        data = self.read(min(FILE_CHUNK, self.info.st_size - offset))
        return {"offset": offset, "chunk": base64.b64encode(data).decode("ascii")}

    def first(self):
        return {"name": self.name, "length": self.info.st_size, **self.chunk(0)}

    def close(self):
        self.stream.close()


def published_output(root, turn, output_id, *, document=False):
    suffix, prefix, limit = (DOCUMENT, "file-", FILE_LIMIT) if document else (IMAGE, "shot-", MAX_BYTES)
    start, end = turn.get("startedAt"), turn.get("completedAt")
    if (turn.get("status") != "completed" or type(start) is not int or type(end) is not int
            or not 0 < start <= end):
        return
    for item in turn.get("items", []):
        if (item.get("type") != "agentMessage" or item.get("phase") not in (None, "final_answer")
                or ((item.get("moderation") or {}).get("display") or {}).get("mode", "show") != "show"):
            continue
        for link in destinations(item.get("text") or "", suffix):
            if prefix + hashlib.sha256(link.encode()).hexdigest() == output_id:
                try:
                    return open_output(root, link, start, end, limit)
                except (OSError, ValueError):
                    return None


def screenshot(root, turn, image_id):
    try:
        output = published_output(root, turn, image_id)
        if output:
            try:
                data = output.read(output.info.st_size)
                return data if image_format(data) else None
            finally:
                output.close()
    except (ValueError, OSError, OverflowError):
        return None


def document_frames(root, turn, file_id):
    try:
        output = published_output(root, turn, file_id, document=True)
    except OverflowError:
        print(json.dumps({"tooLarge": True}))
        return
    if not output:
        print("{}")
        return
    try:
        print(json.dumps(output.first()), flush=True)
        for offset in range(FILE_CHUNK, output.info.st_size, FILE_CHUNK):
            print(json.dumps(output.chunk(offset)), flush=True)
    finally:
        output.close()


if __name__ == "__main__":
    request = json.load(sys.stdin)
    if "fileId" in request:
        document_frames(Path(request["root"]), request["turn"], request["fileId"])
    else:
        sys.stdout.buffer.write(screenshot(Path(request["root"]), request["turn"], request["imageId"]) or b"")
