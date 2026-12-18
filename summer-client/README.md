# Summer Client

Summer Client 0.5.0 由 Rust 命令行程序和 macOS 菜单栏应用组成。登录、文件同步、项目绑定和文件访问均无需安装 Python。同步使用文件管理器的 HTTP 接口，文件访问沿用 ProjectFiles 授权和任务队列。两种功能分别启用。安装或选择配置不会自动上传项目。

## 启动与升级

从旧版升级可保留项目授权、绑定、桌面账号和同步记录。请先按下文迁移运行时和网络启动项。

macOS 13 及以上将压缩包内的 `Summer Client.app` 放入用户的“应用程序”目录。该包是本地开发签名，未经过 Apple 公证。使用与本机兼容的架构构建。升级时先退出客户端，核对安装包摘要与版本，保留旧应用后替换。配置和同步记录放在应用之外。菜单中的“登录 Mac 时打开”由当前用户选择，系统可能要求在登录项中批准。

```sh
cd /path/to/unpacked-distribution
CLIENT="$PWD/Summer Client.app/Contents/MacOS/summer-client"
"$CLIENT" --version
"$CLIENT" device
```

从仓库源码构建可在 macOS 或 Linux 进入 `summer-client` 执行以下命令。当前版本依赖 Unix 目录句柄、权限和文件锁。macOS 菜单需要 Swift 和 AppKit。开发时的集成测试和 macOS 打包脚本使用 Python 3。

```sh
cargo build --locked
cargo test --locked
python3 -B tests/test_client.py -v
python3 -B tests/test_dynamic_files.py -v
python3 -B -m unittest discover -s tests -p "test_runtime.py" -v
python3 -B -m unittest discover -s tests -p "test_network.py" -v
# 可选。用系统浏览器与本机回环测试端点检查授权、刷新、文件传输和退出
SUMMER_TEST_BROWSER=1 python3 -B tests/test_client.py -v
cargo build --release --locked
# 仅 macOS 打包。结果位于仓库 build/summer-client
# 设置 SUMMER_RATHOLE_BINARY 为同架构 rathole 可执行文件绝对路径可随包交付转发引擎
python3 macos/package.py
```

## 运行时和网络连接

0.5.0 将 Codex 执行、项目文件、同步和网络管理放在同一个 `summer-client` 程序中。无须安装独立 Skill 或 Python。运行 Agent 时仍需本机 Codex，可在同一机器启用多个连接，每个连接使用自己的凭据、端口和工作区。退出桌面同步账号不会注销运行时。

### 首次接入

从租户「Agent 管理 → 运行时管理」取得完整报到地址和凭据。在授权设备的交互终端录入，目录权限为 0700，凭据文件为 0600。不要把凭据写在命令行。独立桥接也可继续使用仅含 token 的现有私有 JSON。

```sh
"$CLIENT" runtime configure --config "$CFG" "$CHECK_IN_URL" --workspace "$WORKSPACE"
"$CLIENT" runtime report --config "$CFG" --codex "$CODEX"
```

同一运行时轮换凭据时加 `--replace`。有多环境登记表时，通过 `runtime list --registry "$REGISTRY"` 查看，报到和配置使用 `--registry "$REGISTRY" --env "$NAME"` 代替 `--config`。

### 选择一种执行通道

```sh
# 已有静态转发，监听本机环回地址
"$CLIENT" runtime bridge --direct --runtime-config "$CFG" --port "$PORT" \
  --codex "$CODEX" --codex-home "$CODEX_HOME" --execute-root "$WORKSPACE"

# 或使用 HTTPS/SSE
"$CLIENT" runtime report --config "$CFG" --watch --sse --codex "$CODEX" \
  --codex-home "$CODEX_HOME" --execute-root "$WORKSPACE"
```

托管转发将 `--direct` 替换为 `--report-url "$FORWARD_URL"`，地址为同一运行时的 `/app-server-forward`。使用共享密钥的连接替换为 `--key-file "$KEY_FILE"`。可重复指定 `--execute-root`。只在已获准的运行时启用 `--allow-full-access`，仍由服务端按会话选择权限策略。仅报到不会执行任务。旧的 HTTPS 轮询执行方式改用 `--watch --sse`。私有 CA 使用 `--ca-file`。

任务完成后上传为可选功能。先执行 `"$CLIENT" plan "$SYNC_CONFIG"`，确认后添加 `--upload-after-turn "$SYNC_CONFIG"`，仅接受 upload 配置。仅当前连接提交并成功完成的匹配目录触发同步。不要同时对同一配置启用持续同步。

### 网络管理

```sh
"$CLIENT" network --mode client --manage-listen 127.0.0.1:8234 \
  --password-file "$PASSWORD_FILE" --cache "$PRIVATE_DIR/last-approved.cache"
```

使用与配对一致的专用管理密码。容器也可以使用 RATHOLE_MANAGEMENT_PASSWORD。服务端角色使用 `--mode server`。默认使用随包的 rathole 或 PATH 中的 rathole，也可显式指定 `--rathole`。缓存含转发凭据，须放在授权根目录以外的私有目录。若不启用缓存，进程重启后需重新下发配置。管理端暂时离线时保留最后一次有效转发，显式停用或撤销会停止转发。

### 多连接和菜单栏

在「运行时连接」或「网络连接」下选择「管理连接配置…」，每个连接使用一份私有 JSON。运行时示例：

```json
{"name":"work","args":["bridge","--port","18685","--direct","--runtime-config","/absolute/runtime.json","--codex","/absolute/codex","--execute-root","/absolute/project"]}
```

网络配置的 args 使用 `network` 后面的参数。配置目录为 `~/Library/Application Support/abluepoint/summer-client/runtime` 和 `network`。配置文件需要 0600，使用绝对路径，检查配置来源、目标和权限后再启动。菜单显示各连接的状态，点击未运行的配置可手动启动、再次点击可停止。配置不会自动执行。菜单退出只停止由菜单启动的连接。常驻连接由 launchd 或 systemd 分别运行 `"$CLIENT" runtime start "$PROFILE"` 和 `"$CLIENT" network --profile "$PROFILE"`，退出菜单不影响后台服务。

迁移时先备份原配置和会话，在测试运行时验证。待当前任务结束，按运行时逐个停止旧进程，保留工作目录、Codex 主目录、转发规则、原有运行时凭据和租户授权不变。旧连接的租期最长 45 秒。确认恢复在线、会话清单和执行结果后再清理旧启动项。避免两个连接器同时使用同一运行时。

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

每个运行时只启动一个文件代理，使用一份私有的 `files.json`。独立项目授权无需 Codex。动态项目授权需要本机 Codex App Server，文件代理通过标准输入输出查询项目目录，不发起模型调用。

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

`tokenFile` 可直接指向同一运行时的私有配置，或独立的原始运行时凭据文件。私有 CA 可使用 `caFile`。只有明确设置 `allowLoopbackHttp: true` 时才允许本机 127.0.0.1 或 [::1] 的 HTTP 源。

```sh
FILES="$HOME/.config/summer/files.json"
"$CLIENT" bind "$FILES" 22222222-2222-4222-8222-222222222222
"$CLIENT" files "$FILES"
```

bind 在本机该项目根目录创建或核验 `.summer-project.json`。已有绑定不匹配时拒绝覆盖。也可完成绑定后从菜单选择文件授权配置，勾选“提供项目文件访问”。

在「项目文件」打开子目录、预览文本、上传或下载。文本预览最多 64 KiB，页面上传最多 8 MiB 且不覆盖同名文件，下载分段校验元数据并限制为 64 MiB。无代理响应时请确认运行时和项目授权。使用 OAuth 时还需相应运行时读写 scope。若项目已有平台“项目文件授权”，ProjectFiles 优先路由至该共享仓库的项目命名空间，与项目中指定的同步目录分别管理。
