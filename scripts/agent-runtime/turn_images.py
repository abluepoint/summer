"""Read a screenshot published by a completed Codex turn, on the machine that ran it."""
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


def destinations(text):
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
            if re.search(r"\.(?:png|jpe?g|webp|gif)$", link, re.I):
                yield link


def read_file(root, link, start, end):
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
    with os.fdopen(file, "rb") as stream:
        info = os.fstat(file)
        # Codex times have second precision. Refuse pre-existing and replaced files.
        if (not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or not 0 < info.st_size <= MAX_BYTES
                or not start <= info.st_mtime < end + 1 or not start <= info.st_ctime < end + 1):
            return
        header = stream.read(12)
        if not image_format(header):
            return
        data = header + stream.read(info.st_size)
        after = os.fstat(file)
        if len(data) == info.st_size == after.st_size and after.st_ctime_ns == info.st_ctime_ns:
            return data


def screenshot(root, turn, image_id):
    start, end = turn.get("startedAt"), turn.get("completedAt")
    if (turn.get("status") != "completed" or type(start) is not int or type(end) is not int
            or not 0 < start <= end):
        return
    for item in turn.get("items", []):
        if (item.get("type") != "agentMessage" or item.get("phase") not in (None, "final_answer")
                or ((item.get("moderation") or {}).get("display") or {}).get("mode", "show") != "show"):
            continue
        for link in destinations(item.get("text") or ""):
            if "shot-" + hashlib.sha256(link.encode()).hexdigest() == image_id:
                try:
                    return read_file(root, link, start, end)
                except (OSError, ValueError):
                    return None


if __name__ == "__main__":
    request = json.load(sys.stdin)
    sys.stdout.buffer.write(screenshot(Path(request["root"]), request["turn"], request["imageId"]) or b"")
