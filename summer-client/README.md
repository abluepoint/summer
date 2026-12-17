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
python3 -B tests/test_dynamic_files.py -v
# 可选。用系统浏览器与本机回环测试端点检查授权、刷新、文件传输和退出
SUMMER_TEST_BROWSER=1 python3 -B tests/test_client.py -v
cargo build --release --locked
# 仅 macOS 打包。结果位于仓库 build/summer-client
python3 macos/package.py
```

## 账号登录与切换

从 0.3.1 起，登录和切换账号默认请求记住桌面登录。配套服务会在个人「会话管理」中单列 `summer-desktop` 会话，期限从本次授权起固定七天。退出应用、重启 Mac 或网页登录空闲超时后，重新打开客户端即可恢复。服务不可用时菜单会显示上次登录，联网后再打开菜单即可重试。客户端不保存账号密码。

升级前已有的授权沿用原到期时间，重新登录才启用新期限。旧版服务仍按网页登录期限处理，请在网页登录时勾选「记住我」。主动退出来源网页登录、撤销对应会话、停用账号或更改密码后，需要重新登录。

1. 点击 Mac 菜单栏的双箭头图标，选择「登录 Summer…」。填写服务地址，例如 `https://summer.example.org`。如已选择配置，首次登录会预填其中的地址。核对地址后点「继续」。无需先选择项目。
2. 在默认浏览器登录，完成所需的二次验证并确认同步权限。已有浏览器登录态可复用。收到成功提示后，回到菜单栏查看「当前用户」和「服务地址」。
3. 选择「切换账号…」，在系统提供的独立浏览器窗口登录另一个账号。若无法打开独立窗口，可按提示复制一次性链接到隐私窗口。取消、授权失败或重复选择原账号都会保留原登录。
4. 选择「退出登录」可撤销该服务在本机的桌面授权。所有使用这份授权的项目都需重新登录。等待服务端确认后，菜单恢复「登录 Summer…」。如网络异常导致撤销失败，请联网重试。要改用其他服务，退出后在登录对话框中更改地址。

切换或退出前，请先停止「持续同步」并等待正在处理的操作完成。选择配置、登录和切换账号均不会启动同步。退出登录保留项目配置、浏览器会话和独立的项目文件访问。「退出 Summer Client」会停止本应用启动的进程，保留桌面登录。「登录 Mac 时打开」只控制开机自启。

## 配置文件同步

1. 在租户的「Agent 管理 → Agent 执行」编辑项目，选择运行时本机目录和该项目专用的非空存储库子目录。先在文件管理器建立子目录。每个项目使用独立目录，避免同步到存储库根目录或其他项目。
2. 在项目「更多操作 → 项目文件 → 同步配置」下载 `summer-sync.json`。确认 server 指向可信的 Summer 服务，文件中不包含令牌。
3. 点击菜单栏「选择同步配置…」或「更换同步配置…」，核对服务地址、目录和方向。客户端把下载的无凭据配置复制到当前用户的私有目录。同一服务的项目可共用当前账号。
4. 点击「预览变更」，核对待传输文件，再选择「立即同步」或「持续同步」。客户端会在每轮传输前检查当前账号对该项目的访问权和目录映射。换账号后请按需更换项目配置。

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
SERVER="https://summer.example.org"
"$CLIENT" login "$SERVER"
"$CLIENT" auth-status "$SERVER"
# 需要更换账号时，在浏览器隐私窗口中打开命令给出的一次性地址
"$CLIENT" switch-account "$SERVER"

CFG="$HOME/.config/summer/demo/sync.json"
"$CLIENT" plan "$CFG"
"$CLIENT" sync "$CFG"
"$CLIENT" status "$CFG"
"$CLIENT" watch "$CFG"
# 停止监听后按需撤销
"$CLIENT" logout "$SERVER"
```

服务端必须已包含项目映射接口和摘要接口。客户端每轮按服务器、租户、项目、运行时和两侧位置校验映射。服务地址使用 HTTPS，开发时仅环回 IP 可用 HTTP。受控本机集成测试可设置 `sessionCookie: true`，从私有文件读取本次测试登录的短期会话值，发起修改请求时携带 CSRF 标头。客户端不会提取浏览器凭据。

### 登录与自动续期

- 客户端直接打开系统浏览器，使用授权码和 S256 PKCE，临时监听本机 127.0.0.1 的随机端口，三分钟超时。密码、二次验证和登录 Cookie 由浏览器处理。
- 从 0.3.0 起，macOS 钥匙串或 Linux 私有目录中的授权按服务地址（协议、主机、端口）保存。同一服务只保留一个当前账号，登录不依赖项目目录。用户名来自服务端签发的桌面访问令牌，仅供显示。命令行 `auth-status` 查看本地记录，`--refresh` 在令牌即将到期时尝试续期，`--json` 供菜单读取。
- 升级 0.2.0 时需重新登录一次。旧版按项目保存的授权不会自动成为整个服务的登录，可用 `"$CLIENT" logout --legacy "$CFG"` 单独撤销。原命令传入配置路径仍可使用，会按其中的服务地址选择账号。
- 同一服务的登录、切换、退出和单轮同步操作互斥。多个项目可先后同步。CLI 监听期间若另一进程切换到不同账号，原监听在下一轮传输前停止。
- 访问令牌有效期为 15 分钟。每次文件请求前检查有效期，剩余不足一分钟时自动换取新令牌。读取遇到 401 时最多续期并重试一次。写入操作先确认进度再继续，不盲目重放。授权撤销或过期后停止监听并提示重新登录。
- 刷新令牌每次轮换，整个授权最长七天，刷新不会延长截止时间。桌面授权到期后重新登录即可。
- 原有显式 tokenFile 和测试 sessionCookie 模式继续受支持。旧模板中的 /path/to/private/access-token 占位符会自动按浏览器授权处理。切换真实外部令牌配置到浏览器模式时，先移除这两个字段。

### 文件一致性

- `upload` 为本机向存储库上传，`download` 为存储库向本机下载，`both` 为双向。下载和双向模式会写入本机目录，只应对可信存储库启用。修改配置后重新启动监听。
- 首次或手动执行时扫描全部目录并核对 SHA-256。监听模式在本机变更后合并事件，按文件标识、大小和时间戳过滤未变项，每五分钟重新全量核对。变更以整份文件传输，上传每片 2 MiB，客户端 SQLite 保存上传 ID，重试时按服务器确认的偏移量续传。上传总大小仍受服务端和代理限制。下载失败后从头重试。
- 上传复用文件管理器的仅新增接口。初版文件为 `demo.txt`，后续版本为 `demo.txt.summer-v00000001` 等并排文件。客户端读取序号最高的版本。八位数字版本后缀为保留格式，普通文件管理器会列出各版原件，初版内容不改。不要手动编辑旧版本或将目录用于其他命名规则。
- 初次同名内容不同、两侧均已修改或同步过的文件一侧消失时，不覆盖现有数据，不传播删除。冲突会列出路径并返回非零状态。手工备份后将两端最新内容对齐，再执行同步。下载替换时旧文件保留在同级隐藏的 `.summer-prev-*` 目录。历史版本不会自动清理。
- 默认排除点开头的文件与目录、符号链接、多硬链接文件、常用构建缓存和常见的密钥、凭据文件。空目录不会单独同步。exclude 按各级目录或文件的完整名称匹配，不区分大小写。文件名筛选无法识别内容中的秘密，启用前先审阅预览结果。
- 菜单栏日志位于 `~/Library/Logs/abluepoint/summer-client`。退出应用会停止由该应用启动的任务。要停用下次启动时的持续同步或文件代理，先取消对应菜单的勾选。

## 在 Summer 中浏览本机项目文件

需要 Python 3.9+。每个运行时只启动一个文件代理，使用一份私有的 `files.json`。浏览项目文件和同步存储库分别启用。

### 一次授权访问动态 Codex 项目

在主运行时的服务端配置中将 `summer.development.execution.remote.projects` 设为字符串 `"*"`。保留原有租户、桌面账号、工作区和附加目录。连接器用 `--execute-root` 指定允许的工作区，可为多个项目指定共同的父目录。未启用通配符时仍按原项目 ID 名单显示，空名单不会自动开放。

文件代理与连接器使用同一台机器、同一个支持 `project/read` 的 Codex 可执行文件和同一个 Codex 主目录。`enterprise` 填租户标识，`owner` 填绑定桌面的 Summer 用户名。`roots` 填允许访问的工作区，配置、凭据和 Codex 主目录须放在范围之外。以下示例允许读取项目。设为 `WRITE` 后，仍须具备上传接口权限并启用工作区写入，才能新增文件。

```json
{
  "server": "https://summer.example.org",
  "runtimeId": "11111111-1111-4111-8111-111111111111",
  "tokenFile": "/Users/example/.config/summer/runtime.json",
  "grants": [],
  "codexProjects": {
    "enterprise": "example",
    "owner": "alice",
    "access": "READ",
    "executable": "/opt/homebrew/bin/codex",
    "home": "/Users/example/.codex",
    "roots": ["/Users/example/Projects"]
  }
}
```

用 `"$CLIENT" files "$FILES"` 启动文件代理。刷新「Agent 执行」后，已有和新增的授权项目可从「更多操作 → 项目文件」直接访问。动态项目无需执行 `bind` 或创建绑定文件。仅在需要同步时使用「配置同步目录」。只有修改运行时策略才需要重启对应进程，新增项目无需重启。

### 单独授权已保存的项目

使用真实租户、保存的项目 ID、运行时 ID 和用户名。项目 ID 可以从同步配置模板取得。多个独立授权使用互不重叠的根目录。两种模式可以共用一份配置。独立授权优先，明确拒绝、同一运行时保留的绑定记录或与独立授权重叠的目录均不会自动转为动态授权。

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

### 从执行回复下载文件

使用随包更新的 summer-connect 启动执行连接器后，Agent 执行页可按已完成轮次下载工作目录中的交付文件。历史回复也可使用，原文件需仍在且未变更。普通文件上限 100 MiB，支持显示进度、取消和重试。截图上限 12 MiB。此功能无需开启项目同步或上传归档。详见[会话图片和文件下载](../docs/specs/development-agent-runtime.md#在会话里查看图片和下载交付文件)。

### 执行成功后上传

如需在每轮任务成功后归档，在已核对预览的前提下，给新版 summer-connect 的 rathole 桥接命令或 HTTPS 持续执行命令追加以下参数。

```sh
--upload-after-turn "$CLIENT" "$CFG"
```

只允许 upload 模式。客户端程序及配置必须放在执行根目录之外。只有本连接提交并确认的轮次在配置的确切工作目录成功完成，才会触发该目录的一次增量扫描。失败、中断、其他项目和重复的完成事件均不会触发。多个事件可合并处理，后台结果写入连接器日志。配置变化后需在空闲时重启连接器，同一配置不要同时开启持续同步。
