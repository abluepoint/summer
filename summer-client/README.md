# Summer Client

本地客户端由 Rust 命令行程序、macOS 菜单栏应用和可选 Python 适配器组成。同步使用现有文件管理器的 HTTP 接口，项目文件访问沿用 ProjectFiles 的授权、文件代理和 Redis 任务队列。两种功能分别启用，均可独立于 Codex 运行。安装或选择配置不会自动上传项目。

## 启动与升级

macOS 13 及以上将压缩包内的 `Summer Client.app` 放入用户的“应用程序”目录。该包是本地开发签名，未经过 Apple 公证。使用与本机兼容的架构构建。升级时先退出客户端，核对安装包摘要与版本，保留旧应用后替换。配置和同步记录放在应用之外。菜单中的“登录 Mac 时打开”由当前用户选择，系统可能要求在登录项中批准。

```sh
cd /path/to/unpacked-distribution
CLIENT="$PWD/Summer Client.app/Contents/MacOS/summer-client"
"$CLIENT" --version
"$CLIENT" device
```

从仓库源码构建可在 macOS 或 Linux 进入 `summer-client` 执行以下命令。当前版本依赖 Unix 目录句柄、权限和文件锁。macOS 菜单需要 Swift 和 AppKit。

```sh
cargo build --locked
cargo test --locked
python3 -B tests/test_client.py -v
# 可选。用系统浏览器与本机回环测试端点检查授权、刷新、文件传输和退出
SUMMER_TEST_BROWSER=1 python3 -B tests/test_client.py -v
cargo build --release --locked
# 仅 macOS 打包。结果位于仓库 build/summer-client
python3 macos/package.py
```

## 配置文件同步

1. 在租户的「Agent 管理 → Agent 执行」编辑项目，选择运行时本机目录和该项目专用的非空存储库子目录。先在文件管理器建立子目录。每个项目使用独立目录，避免同步到存储库根目录或其他项目。
2. 在「更多操作 → 项目文件 → 同步配置」下载 JSON。确认 server 指向可信的 Summer 服务，文件中不包含令牌。
3. 在 macOS 菜单栏点击「登录 Summer…」。首次选择下载的配置，核对服务器、目录和方向。客户端把下载的无凭据配置复制到当前用户的私有目录。
4. 在系统默认浏览器中登录、完成所需的二次验证，并确认同步权限。已有浏览器登录态可复用。看到登录成功后关闭该标签页。
5. 点击「预览变更」，核对待传输文件，再选择「立即同步」或「持续同步」。退出时先停止持续同步，选择「退出此项目登录」。浏览器登录和 Agent 运行时接入均不受影响。

浏览器登录要求服务端已注册内置公开客户端 `summer-desktop`。使用本次变更对应的 JDBC 授权服务启动时会自动登记。旧版服务端需先升级，避免修改 `summer-ui` 的回调或授权类型。已有项目还需具备运行时使用权、项目访问权及文件管理器相应的读写权限。

### 命令行配置

把配置放在同步目录之外，每个配置目录权限为 0700，配置文件为 0600。以下为示例，旧模板中的 enterpriseId 也可读取。

```json
{
  "server": "https://summer.example.org",
  "tenantId": "example",
  "runtimeId": "11111111-1111-4111-8111-111111111111",
  "projectId": "22222222-2222-4222-8222-222222222222",
  "localDirectory": "/Users/example/Projects/demo",
  "repositoryId": "33333333-3333-4333-8333-333333333333",
  "repositoryDirectory": "projects/demo",
  "mode": "upload",
  "exclude": ["private", "customer-data", "large-cache"]
}
```

```sh
CFG="$HOME/.config/summer/demo/sync.json"
"$CLIENT" login "$CFG"
"$CLIENT" auth-status "$CFG"
"$CLIENT" plan "$CFG"
"$CLIENT" sync "$CFG"
"$CLIENT" status "$CFG"
"$CLIENT" watch "$CFG"
# 停止监听后按需撤销
"$CLIENT" logout "$CFG"
```

服务端必须已包含项目映射接口和摘要接口。客户端每轮按服务器、租户、项目、运行时和两侧位置校验映射。服务地址使用 HTTPS，开发时仅环回 IP 可用 HTTP。受控本机集成测试可设置 `sessionCookie: true`，从私有文件读取本次测试登录的短期会话值，发起修改请求时携带 CSRF 标头。客户端不会提取浏览器凭据。

### 登录与自动续期

- 客户端直接打开系统浏览器，使用授权码和 S256 PKCE，临时监听本机 127.0.0.1 的随机端口，三分钟超时。密码、二次验证和登录 Cookie 由浏览器处理。
- 登录时先验证所选项目的映射。macOS 把令牌保存到系统钥匙串，Linux 使用用户私有目录下的 0600 文件。不同服务地址、租户、运行时、项目及配置路径分别保存授权。切换配置前可先退出旧项目。
- 访问令牌有效期为 15 分钟。每次文件请求前检查有效期，剩余不足一分钟时自动换取新令牌。读取遇到 401 时最多续期并重试一次。写入操作先确认进度再继续，不盲目重放。授权撤销或过期后停止监听并提示重新登录。
- 刷新令牌每次轮换，整个授权最长七天。使用共享登录时原浏览器会话过期或撤销也会使授权失效。需要较长的后台同步时可在可信设备的网页登录页勾选“记住我”。
- 原有显式 tokenFile 和测试 sessionCookie 模式继续受支持。旧模板中的 /path/to/private/access-token 占位符会自动按浏览器授权处理。切换真实外部令牌配置到浏览器模式时，先移除这两个字段。

### 文件一致性

- `upload` 为本机向存储库上传，`download` 为存储库向本机下载，`both` 为双向。下载和双向模式会写入本机目录，只应对可信存储库启用。修改配置后重新启动监听。
- 首次或手动执行时扫描全部目录并核对 SHA-256。监听模式在本机变更后合并事件，按文件标识、大小和时间戳过滤未变项，每五分钟重新全量核对。变更以整份文件传输，上传每片 2 MiB，客户端 SQLite 保存上传 ID，重试时按服务器确认的偏移量续传。上传总大小仍受服务端和代理限制。下载失败后从头重试。
- 上传复用文件管理器的仅新增接口。初版文件为 `demo.txt`，后续版本为 `demo.txt.summer-v00000001` 等并排文件。客户端读取序号最高的版本。八位数字版本后缀为保留格式，普通文件管理器会列出各版原件，初版内容不改。不要手动编辑旧版本或将目录用于其他命名规则。
- 初次同名内容不同、两侧均已修改或同步过的文件一侧消失时，不覆盖现有数据，不传播删除。冲突会列出路径并返回非零状态。手工备份后将两端最新内容对齐，再执行同步。下载替换时旧文件保留在同级隐藏的 `.summer-prev-*` 目录。历史版本不会自动清理。
- 默认排除点开头的文件与目录、符号链接、多硬链接文件、常用构建缓存和常见的密钥、凭据文件。空目录不会单独同步。exclude 按各级目录或文件的完整名称匹配，不区分大小写。文件名筛选无法识别内容中的秘密，启用前先审阅预览结果。
- 菜单栏日志位于 `~/Library/Logs/abluepoint/summer-client`。退出应用会停止由该应用启动的任务。要停用下次启动时的持续同步或文件代理，先取消对应菜单的勾选。

## 在 Summer 中浏览本机项目文件

需要 Python 3.9+。该功能由独立文件代理提供，与存储库同步互不依赖。先为运行时编写私有的 files.json。一个运行时只启用一个文件代理，多个项目使用互不重叠的授权根目录。使用真实租户、保存的项目 ID、运行时 ID 和用户名。项目 ID 可以从同步配置模板取得。

```json
{
  "server": "https://summer.example.org",
  "runtimeId": "11111111-1111-4111-8111-111111111111",
  "tokenFile": "/Users/example/.config/summer/runtime.json",
  "grants": [{
    "enterprise": "example",
    "project": "22222222-2222-4222-8222-222222222222",
    "root": "/Users/example/Projects/demo",
    "readers": ["reader"],
    "writers": ["editor"]
  }]
}
```

`tokenFile` 可直接指向同一运行时的 summer-connect 私有配置，或独立的原始运行时凭据文件。私有 CA 可使用 `caFile`。只有明确设置 `allowLoopbackHttp: true` 时才允许本机 127.0.0.1 或 [::1] 的 HTTP 源。

```sh
FILES="$HOME/.config/summer/files.json"
"$CLIENT" bind "$FILES" 22222222-2222-4222-8222-222222222222
"$CLIENT" files "$FILES"
```

bind 在本机该项目根目录创建或核验 `.summer-project.json`。已有绑定不匹配时拒绝覆盖。也可完成绑定后从菜单选择文件授权配置，勾选“提供项目文件访问”。

在「项目文件」打开子目录、预览文本、上传或下载。文本预览最多 64 KiB，页面上传最多 8 MiB 且不覆盖同名文件，下载分段校验元数据并限制为 64 MiB。无代理响应时请确认运行时和项目授权。使用 OAuth 时还需相应运行时读写 scope。若项目已有平台“项目文件授权”，ProjectFiles 优先路由至该共享仓库的项目命名空间，与项目中指定的同步目录分别管理。

## 保留已有 Agent 运行方式

现有 summer-connect 可继续独立运行。随包的 summer-connect.zip 按原方式安装。也可用以下入口交给原有 Python 桥接器，沿用原有凭据、目录和访问策略。不要对同一运行时重复启动。

```sh
"$CLIENT" agent "$HOME/.codex/skills/summer-connect" -- --help
```

HTTPS/SSE 的配置管理和启动流程仍见随包的 SKILL.md。文件同步无需模型调用，也不会自动更改 Codex 的访问策略。

### 执行成功后上传

如需在每轮任务成功后归档，在已核对预览的前提下，给新版 summer-connect 的 rathole 桥接命令或 HTTPS 持续执行命令追加以下参数。

```sh
--upload-after-turn "$CLIENT" "$CFG"
```

只允许 upload 模式。客户端程序及配置必须放在执行根目录之外。只有本连接提交并确认的轮次在配置的确切工作目录成功完成，才会触发该目录的一次增量扫描。失败、中断、其他项目和重复的完成事件均不会触发。多个事件可合并处理，后台结果写入连接器日志。配置变化后需在空闲时重启连接器，同一配置不要同时开启持续同步。
