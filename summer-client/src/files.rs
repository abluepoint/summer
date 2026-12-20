//! ProjectFiles uses a runtime credential, never the desktop sync login.
//! Only local policy (or a fresh Codex lookup) can supply a root.
mod catalog;
mod operations;
mod transport;
pub use catalog::Policy;
pub use transport::{credential, http, validate_credential};

use crate::{local::Root, private};
use anyhow::{ensure, Context, Result};
use serde::Deserialize;
use serde_json::{json, Map, Value};
use std::path::{Path, PathBuf};

#[derive(Debug)]
struct Fault(&'static str);
impl std::fmt::Display for Fault {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(self.0)
    }
}
impl std::error::Error for Fault {}
const DENIED: Fault = Fault("ACCESS_DENIED");
const INVALID: Fault = Fault("INVALID_REQUEST");
const REFUSED: Fault = Fault("REFUSED");

fn error_code(e: &anyhow::Error) -> &'static str {
    use rustix::io::Errno;
    if let Some(fault) = e.downcast_ref::<Fault>() {
        return fault.0;
    }
    if e.is::<serde_json::Error>() || e.is::<base64::DecodeError>() {
        return INVALID.0;
    }
    let errno = e.downcast_ref::<Errno>().copied().or_else(|| {
        let io = e.downcast_ref::<std::io::Error>()?;
        if io.kind() == std::io::ErrorKind::PermissionDenied {
            return Some(Errno::ACCESS);
        }
        io.raw_os_error().map(Errno::from_raw_os_error)
    });
    match errno {
        Some(Errno::EXIST) => "CONFLICT",
        Some(Errno::NOENT) => "NOT_FOUND",
        Some(Errno::LOOP | Errno::NOTDIR | Errno::ACCESS | Errno::PERM) => REFUSED.0,
        _ => "IO_ERROR",
    }
}

pub fn uuid(raw: &str) -> Result<String> {
    let id = raw.replace('-', "").to_ascii_lowercase();
    ensure!(
        id.len() == 32 && id.bytes().all(|b| b.is_ascii_hexdigit()),
        INVALID
    );
    let formatted = format!(
        "{}-{}-{}-{}-{}",
        &id[..8],
        &id[8..12],
        &id[12..16],
        &id[16..20],
        &id[20..]
    );
    ensure!(
        raw.len() == 32 || raw.eq_ignore_ascii_case(&formatted),
        INVALID
    );
    Ok(formatted)
}

#[derive(Deserialize, serde::Serialize, Clone, PartialEq)]
pub struct Grant {
    pub enterprise: String,
    pub project: String,
    pub root: PathBuf,
    #[serde(default)]
    pub readers: Vec<String>,
    #[serde(default)]
    pub writers: Vec<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Settings {
    runtime_id: String,
    grants: Vec<Grant>,
    token_file: Option<PathBuf>,
    codex_projects: Option<catalog::Policy>,
    server: Option<String>,
    ca_file: Option<PathBuf>,
    #[serde(default)]
    allow_loopback_http: bool,
    local_directory: Option<String>,
    default_file_path: Option<String>,
}

fn overlaps(a: &Path, b: &Path) -> bool {
    a.starts_with(b) || b.starts_with(a)
}

fn validate_root(path: &Path) -> Result<()> {
    let home = std::env::var_os("HOME").context("缺少用户目录")?;
    ensure!(
        path.is_absolute()
            && !Path::new(&home).starts_with(path)
            && path.canonicalize()?.as_os_str() == path.as_os_str(),
        REFUSED
    );
    Root::open(path)?;
    Ok(())
}

impl Settings {
    fn load(config: &Path) -> Result<Self> {
        let mut s: Self =
            serde_json::from_str(&private(config)?).context("项目授权配置格式不正确")?;
        s.validate(&config.canonicalize()?)?;
        Ok(s)
    }
    fn validate(&mut self, config: &Path) -> Result<()> {
        let mut sensitive = vec![config.to_owned()];
        self.runtime_id = uuid(&self.runtime_id)?;
        if let Some(token) = &self.token_file {
            // Binding may happen before the runtime credential is provisioned.
            if token.exists() {
                sensitive.push(token.canonicalize()?);
            }
        }
        for i in 0..self.grants.len() {
            let (previous, rest) = self.grants.split_at_mut(i);
            let g = &mut rest[0];
            g.project = uuid(&g.project)?;
            validate_root(&g.root)?;
            ensure!(
                !g.enterprise.is_empty()
                    && g.readers.iter().chain(&g.writers).all(|s| !s.is_empty())
                    && sensitive.iter().all(|p| !p.starts_with(&g.root))
                    && !previous.iter().any(|p| overlaps(&p.root, &g.root)
                        || (p.enterprise == g.enterprise && p.project == g.project)),
                "项目授权重复、重叠或包含私有配置"
            );
        }
        if let Some(policy) = &mut self.codex_projects {
            policy.validate(&sensitive)?;
        }
        Ok(())
    }
}
pub fn validate_settings(value: Value, config: &Path) -> Result<()> {
    let mut settings: Settings = serde_json::from_value(value)?;
    settings.validate(config)
}

#[derive(Deserialize, PartialEq, Eq, Clone, Copy)]
#[serde(rename_all = "lowercase")]
enum Operation {
    Create,
    Open,
    List,
    Preview,
    Read,
    Add,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Claim {
    operation: Operation,
    enterprise: String,
    runtime: String,
    project: String,
    actor: String,
    path: Vec<String>,
    args: Map<String, Value>,
}

fn execute(settings: &Settings, catalog: &mut catalog::Catalog, data: &[u8]) -> Result<Value> {
    let cmd: Claim = serde_json::from_slice(data)?;
    ensure!(
        cmd.runtime == settings.runtime_id
            && cmd.path.len() <= 32
            && cmd.path.iter().all(|s| crate::local::valid_component(s)),
        INVALID
    );
    if let Some(grant) = settings
        .grants
        .iter()
        .find(|g| g.enterprise == cmd.enterprise && g.project == cmd.project)
    {
        ensure!(
            grant.writers.contains(&cmd.actor)
                || (!matches!(cmd.operation, Operation::Create | Operation::Add)
                    && grant.readers.contains(&cmd.actor)),
            DENIED
        );
        return granted(grant, &cmd);
    }
    let policy = settings.codex_projects.as_ref().ok_or(DENIED)?;
    let root = catalog.resolve(policy, &settings.grants, &cmd)?;
    operations::check_dynamic(&root, &cmd.runtime)?;
    operations::apply_to(&root, cmd.operation, &cmd.path, &cmd.args)
}

pub fn bind(config: &Path, project: &str) -> Result<()> {
    let settings = Settings::load(config)?;
    let project = uuid(project)?;
    let mut matches = settings.grants.iter().filter(|g| g.project == project);
    let g = matches.next().context("未找到项目授权")?;
    ensure!(matches.next().is_none(), "项目授权不唯一");
    let root = Root::open(&g.root)?;
    let mut args = Map::new();
    args.insert("name".into(), Value::String(project));
    match operations::manifest(&root, g, &settings.runtime_id, &args, true) {
        Err(e) if error_code(&e) == "CONFLICT" => {
            operations::manifest(&root, g, &settings.runtime_id, &args, false)
                .context("已有绑定与项目不一致，已保留原记录")?;
        }
        other => {
            other?;
        }
    }
    Ok(())
}

pub fn serve(config: &Path) -> Result<()> {
    serve_with_status(config, || Ok(()))
}
pub fn serve_with_status(config: &Path, ready: impl FnOnce() -> Result<()>) -> Result<()> {
    let settings = Settings::load(config)?;
    let mut catalog = catalog::Catalog::default();
    transport::serve(&settings, ready, |data| {
        match execute(&settings, &mut catalog, data) {
            Ok(v) => json!({"value": v}),
            Err(e) => json!({"error": error_code(&e)}),
        }
    })
}

fn granted(grant: &Grant, cmd: &Claim) -> Result<Value> {
    let root = Root::open(&grant.root)?;
    let name = operations::manifest(
        &root,
        grant,
        &cmd.runtime,
        &cmd.args,
        cmd.operation == Operation::Create,
    )?;
    if matches!(cmd.operation, Operation::Create | Operation::Open) {
        return Ok(json!({"name": name}));
    }
    operations::apply_to(&root, cmd.operation, &cmd.path, &cmd.args)
}

/// The authenticated bridge supplies its own roots. Never open a path outside that set.
pub fn workspace_request(roots: &[PathBuf], input: &Value, mut upload: String) -> Value {
    let result = (|| -> Result<Value> {
        let directory = Path::new(input["directory"].as_str().ok_or(INVALID)?);
        let parent = roots
            .iter()
            .find(|r| directory.starts_with(r))
            .ok_or(DENIED)?;
        let relative = directory.strip_prefix(parent)?;
        ensure!(
            relative
                .iter()
                .all(|s| s.to_str().is_some_and(local_component))
                && directory.canonicalize()?.as_os_str() == directory.as_os_str(),
            DENIED
        );
        let operation: Operation = serde_json::from_value(input["operation"].clone())?;
        ensure!(
            !matches!(operation, Operation::Create | Operation::Open),
            DENIED
        );
        let path: Vec<String> = serde_json::from_value(input["path"].clone())?;
        ensure!(
            path.len() <= 32 && path.iter().all(|s| local_component(s)),
            INVALID
        );
        let mut args = input["args"].as_object().ok_or(INVALID)?.clone();
        if operation == Operation::Add {
            ensure!(
                input["args"]["offset"].as_u64() == Some(upload.len() as u64),
                INVALID
            );
            upload.push_str(input["args"]["content"].as_str().ok_or(INVALID)?);
            args.insert("content".into(), Value::String(upload));
        }
        let root = Root::open(directory)?;
        if operation == Operation::List {
            return operations::entries(&root.descend(&path)?, local_component);
        }
        operations::apply_to(&root, operation, &path, &args)
    })();
    match result {
        Ok(value) => json!({"value":value}),
        Err(e) => json!({"error":error_code(&e)}),
    }
}

fn local_component(name: &str) -> bool {
    crate::local::include(name, &[])
}

/// Only the local helper calls this after Java authorizes and supplies a grant.
/// Network claims never accept a root from the server.
pub fn local_request(mut input: Value) -> Value {
    let result = (|| -> Result<Value> {
        let path = PathBuf::from(
            input
                .as_object_mut()
                .and_then(|o| o.remove("root"))
                .and_then(|x| x.as_str().map(str::to_owned))
                .ok_or(INVALID)?,
        );
        validate_root(&path)?;
        input["actor"] = json!("");
        let cmd: Claim = serde_json::from_value(input)?;
        ensure!(
            cmd.path.len() <= 32 && cmd.path.iter().all(|s| crate::local::valid_component(s)),
            INVALID
        );
        let grant = Grant {
            root: path,
            project: cmd.project.clone(),
            enterprise: cmd.enterprise.clone(),
            readers: vec![],
            writers: vec![],
        };
        granted(&grant, &cmd)
    })();
    match result {
        Ok(v) => json!({"value":v}),
        Err(e) => json!({"error":error_code(&e),"message":"本机项目文件操作未完成"}),
    }
}
