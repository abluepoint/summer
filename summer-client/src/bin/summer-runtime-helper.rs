//! Local Java adapter. Reads one bounded request, never listens on the network.
use anyhow::{bail, ensure, Context, Result};
use serde_json::{json, Value};
use std::{
    io::{self, Read, Write},
    path::Path,
};
use summer_client::{files, local, output::Output};
fn main() -> Result<()> {
    let mut data = Vec::new();
    io::stdin()
        .take(32 * 1024 * 1024 + 1)
        .read_to_end(&mut data)?;
    ensure!(data.len() <= 32 * 1024 * 1024, "request too large");
    let v: Value = serde_json::from_slice(&data)?;
    let root = Path::new(v["root"].as_str().context("missing root")?);
    let mut out = io::stdout().lock();
    match std::env::args().nth(1).as_deref() {
        Some("list-folders") => serde_json::to_writer(&mut out, &local::folders(root)?)?,
        Some("project-files") => serde_json::to_writer(&mut out, &files::local_request(v))?,
        Some("turn-output") => {
            if let Some(id) = v["fileId"].as_str() {
                let file = if id.starts_with("input-") {
                    let home = Path::new(v["codexHome"].as_str().context("missing home")?);
                    summer_client::input::open(
                        &v["turn"],
                        id,
                        home,
                        v["threadId"].as_str().context("missing thread")?,
                    )
                } else {
                    let scope = v["codexHome"]
                        .as_str()
                        .map(Path::new)
                        .zip(v["threadId"].as_str());
                    Output::open(root, &v["turn"], id, true, scope)
                };
                match file {
                    Ok(mut file) => {
                        let mut offset = 0;
                        while !file.done() {
                            writeln!(out, "{}", file.chunk(offset)?)?;
                            offset += 768 * 1024;
                        }
                    }
                    Err(_) => writeln!(out, "{}", json!({}))?,
                }
            } else if let Some(id) = v["imageId"].as_str() {
                if let Ok(data) =
                    Output::open(root, &v["turn"], id, false, None).and_then(Output::screenshot)
                {
                    out.write_all(&data)?
                }
            }
        }
        _ => bail!("unknown local operation"),
    }
    Ok(())
}
