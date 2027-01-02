//! Only a visible final answer from the completed turn may publish a file.
use crate::local::{regular, Root};
use anyhow::{ensure, Context, Result};
use base64::{engine::general_purpose::STANDARD, Engine};
use percent_encoding::percent_decode_str;
use regex::Regex;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{
    fs::{File, Metadata},
    io::Read,
    os::unix::fs::MetadataExt,
    path::Path,
    sync::LazyLock,
};

const CHUNK: u64 = 768 * 1024;
const LIMIT: u64 = 100 * 1024 * 1024;
const IMAGE_LIMIT: u64 = 12 * 1024 * 1024;
const VISUALIZATION_LIMIT: u64 = 1024 * 1024;

pub(crate) fn within_window(info: &Metadata, start: i64, end: i64) -> bool {
    let window = start..=end;
    if !window.contains(&info.mtime()) {
        return false;
    }
    if window.contains(&info.ctime()) {
        return true;
    }
    // Opening a document on macOS can update Finder attributes and hence
    // ctime. Require independent creation evidence as well as the write time.
    // Continue checking both nanosecond timestamps on every chunk.
    cfg!(target_os = "macos")
        && info.ctime() > end
        && info.uid() == rustix::process::getuid().as_raw()
        && info
            .created()
            .ok()
            // APFS can move birth time back to a restored mtime. Equal
            // timestamps don't independently identify the original file.
            .filter(|birth| info.modified().is_ok_and(|modified| *birth < modified))
            .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
            .is_some_and(|time| window.contains(&(time.as_secs() as i64)))
}

pub fn image_format(bytes: &[u8]) -> Option<&'static str> {
    if bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
        Some("png")
    } else if bytes.starts_with(b"\xff\xd8\xff") {
        Some("jpg")
    } else if bytes.starts_with(b"GIF87a") || bytes.starts_with(b"GIF89a") {
        Some("gif")
    } else if bytes.starts_with(b"RIFF") && bytes.get(8..12) == Some(b"WEBP") {
        Some("webp")
    } else {
        None
    }
}

static LINK: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r#"\[[^\]\n]{0,512}\]\(\s*(?:<([^<>\n]+)>|((?:[^\s()<>\\]|\([^\s()]{1,256}\))+))(?:[ \t]+(?:"[^"\n]*"|'[^'\n]*'))?\s*\)"#).unwrap()
});
// Citations carry a literal filesystem path, not a URL. Source citations never publish a file.
static CITATION: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r#":codex-file-citation\{path="([^"\r\n]+)"[ \t]+purpose="output"\}"#).unwrap()
});

fn matches_target(path: &str, id: &str, doc: bool) -> bool {
    let Some((_, ext)) = path.rsplit_once('.') else {
        return false;
    };
    let ext = ext.to_ascii_lowercase();
    let allowed = if doc {
        matches!(
            ext.as_str(),
            "zip"
                | "txt"
                | "svg"
                | "drawio"
                | "doc"
                | "docx"
                | "xls"
                | "xlsx"
                | "ppt"
                | "pptx"
                | "pdf"
                | "md"
                | "markdown"
                | "htm"
                | "html"
        )
    } else {
        matches!(ext.as_str(), "png" | "jpg" | "jpeg" | "webp" | "gif")
    };
    let prefix = if doc { "file-" } else { "shot-" };
    allowed && id == format!("{prefix}{:x}", Sha256::digest(path.as_bytes()))
}

enum Published {
    Link(String),
    Visualization(String),
}

// Keep the existing file channel, but a Markdown download must never satisfy
// a request for executable content (or grant access to the visualization tree).
fn visualization(line: &str, id: &str) -> Option<Published> {
    let line = line.trim_end();
    let raw = line
        .strip_prefix('\u{e200}')
        .unwrap_or(line)
        .strip_prefix("visualize\u{e202}")?
        .strip_suffix('\u{e201}')?;
    let reference: Value = serde_json::from_str(raw).ok()?;
    let path = reference["path"].as_str()?;
    if path.len() > 4096
        || !path.starts_with('/')
        || !path.to_ascii_lowercase().ends_with(".html")
        || path
            .split('/')
            .skip(1)
            .any(|part| matches!(part, "" | "." | ".."))
        || reference.get("mode").is_some_and(|mode| mode != "wide")
    {
        return None;
    }
    let hash = Sha256::digest(format!("visualize:{path}"));
    (id == format!("file-{hash:x}")).then(|| Published::Visualization(path.to_owned()))
}

fn destination(text: &str, id: &str, doc: bool) -> Option<Published> {
    let mut fence = None;
    for line in text.lines() {
        let trimmed = line.trim_start_matches(' ');
        let indent = line.len() - trimmed.len();
        let marker = trimmed.chars().next().unwrap_or(' ');
        let n = trimmed.chars().take_while(|&c| c == marker).count();
        if let Some((c, len)) = fence {
            if indent <= 3 && c == marker && n >= len && trimmed.trim_end().len() == n {
                fence = None
            }
            continue;
        }
        if indent > 3 || line.starts_with('\t') {
            continue;
        }
        if matches!(marker, '~' | '\x60') && n >= 3 {
            fence = Some((marker, n));
            continue;
        }
        if doc {
            if let Some(target) = visualization(trimmed, id) {
                return Some(target);
            }
        }
        // Don't join text across inline code spans.
        let mut rest = line;
        loop {
            let (plain, tail) = rest.split_once('\x60').unwrap_or((rest, ""));
            for capture in CITATION.captures_iter(plain) {
                let path = capture.get(1)?.as_str();
                if !plain[..capture.get(0)?.start()].ends_with('\\')
                    && path.len() <= 4096
                    && matches_target(path, id, doc)
                {
                    return Some(Published::Link(path.to_owned()));
                }
            }
            for capture in LINK.captures_iter(plain) {
                let start = capture.get(0)?.start();
                if plain[..start].ends_with('\\') {
                    continue;
                }
                let raw = capture.get(1).or_else(|| capture.get(2))?.as_str();
                if raw.chars().count() > 4096 {
                    continue;
                }
                let Some(path) = raw
                    .split(['?', '#'])
                    .next()
                    .and_then(|s| percent_decode_str(s).decode_utf8().ok())
                else {
                    continue;
                };
                if matches_target(&path, id, doc) {
                    return Some(Published::Link(path.into_owned()));
                }
            }
            let width = 1 + tail.bytes().take_while(|c| *c == 96).count();
            let Some((_, after)) = tail[width - 1..].split_once(&"\x60".repeat(width)) else {
                break;
            };
            rest = after;
        }
    }
    None
}

pub struct Output {
    file: File,
    info: Metadata,
    name: String,
    offset: u64,
}
impl Output {
    pub fn open(
        root: &Path,
        turn: &Value,
        id: &str,
        doc: bool,
        codex: Option<(&Path, &str)>,
    ) -> Result<Self> {
        let timestamp = |k: &str| turn[k].as_i64().context("missing timestamp");
        let (start, end) = (timestamp("startedAt")?, timestamp("completedAt")?);
        ensure!(
            start > 0 && end >= start && turn["status"] == "completed",
            "unfinished turn"
        );
        let target = turn["items"]
            .as_array()
            .context("missing messages")?
            .iter()
            .filter(|i| {
                i["type"] == "agentMessage"
                    && (i["phase"].is_null() || i["phase"] == "final_answer")
                    && i["moderation"]["display"]
                        .get("mode")
                        .is_none_or(|v| v == "show")
            })
            .find_map(|i| {
                let target = destination(i["text"].as_str()?, id, doc)?;
                if matches!(target, Published::Visualization(_))
                    && (i["delivery"] == "async"
                        || i["questions"].as_array().is_some_and(|q| !q.is_empty()))
                {
                    return None;
                }
                Some(target)
            })
            .context("missing published link")?;
        let is_visualization = matches!(target, Published::Visualization(_));
        let link = match target {
            Published::Link(link) | Published::Visualization(link) => link,
        };
        let raw = link
            .strip_prefix("file://")
            .filter(|p| p.starts_with('/'))
            .or_else(|| link.strip_prefix("sandbox:").filter(|p| p.starts_with('/')))
            .unwrap_or(&link);
        ensure!(
            root.parent().is_some()
                && !raw.starts_with("//")
                && !raw.contains([':', '\\'])
                && !raw.chars().any(char::is_control),
            "invalid link"
        );
        let path = Path::new(raw);
        // Codex Desktop uses <home>/visualizations/YYYY/MM/DD/<thread>/.
        // Only the exact published file can leave the thread workspace.
        let (base, rel) = if !path.is_absolute() {
            (root, path)
        } else if let Ok(relative) = path.strip_prefix(root) {
            (root, relative)
        } else if is_visualization {
            let (home, thread) = codex.context("missing visualization scope")?;
            let relative = path.strip_prefix(home)?;
            let parts: Vec<_> = relative.iter().collect();
            ensure!(
                parts.len() == 6
                    && parts[0] == "visualizations"
                    && parts[4] == thread
                    && parts[1..4].iter().zip([4, 2, 2]).all(|(part, len)| {
                        part.len() == len && part.as_encoded_bytes().iter().all(u8::is_ascii_digit)
                    }),
                "invalid visualization directory"
            );
            (home, relative)
        } else {
            ensure!(!doc, "document outside workspace");
            // Use the known macOS aliases without following arbitrary symlinks.
            let base = if cfg!(target_os = "macos")
                && (path.starts_with("/var/folders") || path.starts_with("/tmp"))
            {
                Path::new("/private")
            } else {
                Path::new("/")
            };
            (base, path.strip_prefix("/")?)
        };
        let parts: Vec<String> = rel
            .iter()
            .map(|v| v.to_string_lossy().into_owned())
            .collect();
        let (name, parents) = parts.split_last().context("missing filename")?;
        ensure!(crate::local::valid_component(name), "invalid filename");
        let file = regular(&Root::open(base)?.descend(parents)?, name)?;
        let info = file.metadata()?;
        ensure!(
            !is_visualization || info.len() <= VISUALIZATION_LIMIT,
            "oversized visualization"
        );
        ensure!(
            info.len() > 0 && within_window(&info, start, end),
            "not a turn output"
        );
        Ok(Self::new(file, info, name.clone()))
    }
    pub(crate) fn new(file: File, info: Metadata, name: String) -> Self {
        Self {
            file,
            info,
            name,
            offset: 0,
        }
    }
    pub fn done(&self) -> bool {
        self.offset == self.info.len()
    }
    fn read(&mut self, n: u64) -> Result<Vec<u8>> {
        let mut data = vec![0; n as usize];
        self.file.read_exact(&mut data)?;
        let m = self.file.metadata()?;
        let stamp = |s: &Metadata| {
            (
                s.len(),
                s.mtime(),
                s.mtime_nsec(),
                s.ctime(),
                s.ctime_nsec(),
                s.nlink(),
            )
        };
        ensure!(
            stamp(&m) == stamp(&self.info) && m.nlink() == 1,
            "output changed"
        );
        self.offset += n;
        Ok(data)
    }
    pub fn screenshot(mut self) -> Result<Vec<u8>> {
        ensure!(self.info.len() <= IMAGE_LIMIT, "oversized image");
        let data = self.read(self.info.len())?;
        ensure!(image_format(&data).is_some(), "invalid screenshot");
        Ok(data)
    }
    pub fn chunk(&mut self, offset: u64) -> Result<Value> {
        ensure!(self.offset == offset && !self.done(), "invalid offset");
        let len = self.info.len();
        if len > LIMIT {
            self.offset = len;
            return Ok(json!({"tooLarge":true}));
        }
        let mut result =
            json!({"offset":offset,"chunk":STANDARD.encode(self.read(CHUNK.min(len-offset))?)});
        if offset == 0 {
            result["name"] = json!(self.name);
            result["length"] = json!(len)
        }
        Ok(result)
    }
}
