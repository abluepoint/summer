use super::images::CHUNK;
use anyhow::{ensure, Context, Result};
use base64::{engine::general_purpose::STANDARD, Engine};
use serde_json::{json, Value};
use std::path::{Path, PathBuf};
use summer_client::output::Output;

#[derive(Default)]
pub struct Transfer {
    image: Option<(String, usize)>,
    file: Option<(Output, PathBuf)>,
}
impl Transfer {
    fn image(&mut self, data: String) -> Result<Value> {
        let len = data.len();
        ensure!(
            len > 0 && len <= 16 * 1024 * 1024 && data.is_ascii(),
            "invalid image"
        );
        self.image = Some((data, 0));
        Ok(json!({"length":len,"chunk":self.next_image(0)?}))
    }
    pub fn next_image(&mut self, offset: usize) -> Result<String> {
        let (s, pos) = self.image.as_mut().context("no image")?;
        ensure!(offset == *pos, "wrong offset");
        *pos = (offset + CHUNK).min(s.len());
        let data = s[offset..*pos].to_owned();
        if *pos == s.len() {
            self.image = None;
        }
        Ok(data)
    }
    pub fn next_file(&mut self, offset: u64, root: &Path) -> Result<Value> {
        let (mut file, path) = self.file.take().context("no file")?;
        ensure!(path == root, "thread changed");
        let part = file.chunk(offset)?;
        if !file.done() {
            self.file = Some((file, path))
        }
        Ok(part)
    }
    pub fn generated(&mut self, p: &Value, v: &Value) -> Result<Value> {
        self.image = None;
        let row = &v["data"][0];
        let item = &row["item"];
        ensure!(
            v["data"].as_array().is_some_and(|a| a.len() == 1)
                && row["turnId"] == p["turnId"]
                && item["id"] == p["itemIds"][0]
                && item["type"] == "imageGeneration"
                && item["status"] == "completed",
            "not requested image"
        );
        let img = self.image(item["result"].as_str().context("no image")?.to_owned())?;
        Ok(
            json!({"length":img["length"],"data":[{"turnId":row["turnId"],"item":{"id":item["id"],"type":"imageGeneration","status":"completed","result":img["chunk"]}}]}),
        )
    }
    pub fn published(&mut self, p: &Value, v: &Value, root: &Path, home: &Path) -> Result<Value> {
        *self = Self::default();
        let Some(turn) = v["data"]
            .as_array()
            .context("missing turns")?
            .iter()
            .find(|t| t["id"] == p["turnId"])
        else {
            return Ok(json!({"nextCursor":v["nextCursor"]}));
        };
        let doc = p.get("fileId").is_some();
        let key = if doc { "fileId" } else { "imageId" };
        let id = p[key].as_str().context("missing output")?;
        let mut file = if doc && id.starts_with("input-") {
            summer_client::input::open(turn, id, home, p["threadId"].as_str().context("thread")?)?
        } else {
            let scope = p["threadId"].as_str().map(|thread| (home, thread));
            Output::open(root, turn, id, doc, scope)?
        };
        let mut result = if doc {
            let first = file.chunk(0)?;
            if !file.done() {
                self.file = Some((file, root.to_owned()))
            }
            first
        } else {
            self.image(STANDARD.encode(file.screenshot()?))?
        };
        result["turnId"] = turn["id"].clone();
        result[key] = p[key].clone();
        Ok(result)
    }
}

pub fn redact(v: &mut Value) {
    if let Some(obj) = v.as_object_mut() {
        if obj.get("type").is_some_and(|t| t == "imageGeneration") {
            obj.remove("result");
        }
        if obj.get("type").is_some_and(|t| t == "userMessage") {
            if let Some(parts) = obj.get_mut("content").and_then(Value::as_array_mut) {
                for item in parts.iter_mut().filter_map(Value::as_object_mut) {
                    if item
                        .get("type")
                        .is_some_and(|k| k == "localImage" || k == "image")
                    {
                        item.remove("path");
                        item.remove("url");
                    }
                }
            }
        }
        for inner in obj.values_mut() {
            redact(inner)
        }
    } else if let Some(arr) = v.as_array_mut() {
        for inner in arr {
            redact(inner)
        }
    }
}
