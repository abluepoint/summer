# 任务开发运行时 Java 接口

Summer Sample 使用 `AgentRuntime` 执行一次开发指令、接收文本和步骤进度、处理工具审批或问题，并请求中断。同机 Codex 支持 Java 直连。受管执行由 Summer Client 分别连接 Codex App Server、Claude Code 或 DeepSeek Harness。任务服务负责选择运行时、校验任务权限和保存执行记录。接口在 [`AgentRuntime.java`](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/development/AgentRuntime.java) 定义。

## 服务端项目文件接口

[`ProjectFiles`](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/development/ProjectFiles.java) 由服务端业务代码调用。每次调用传入已认证主体，以及租户、运行时和项目标识。直连项目由服务端从当前用户的项目解析目录，客户端按执行目录限制访问。使用显式绑定的项目在创建时写入绑定记录，打开和后续操作校验同一份记录。

| 方法 | 语义 |
| --- | --- |
| `create(project, actor, name)` | 在已授权目录创建项目绑定记录。已有记录时报告冲突。 |
| `open(project, actor)` | 按项目标识打开已绑定的目录。 |
| `list(project, actor, folder)` | 返回当前目录的可见文件及子目录元数据。 |
| `addFile(project, actor, path, content)` | 将显式提供的字节保存到项目路径，最多 8 MiB。同名文件保留并报告冲突。 |
| `preview(project, actor, path)` | 返回文件元数据，受支持的 UTF-8 文本最多预览 64 KiB。 |
| `read(project, actor, path, offset, maxBytes)` | 显式获取指定字节区间，每次最多 64 KiB。 |

同机配置在 macOS 或 Linux 的文件所在设备上启用，要求可使用支持目录句柄和原子硬链接的文件系统和 Summer Client 的 Rust 文件辅助程序。所有文件操作在运行时进程中执行，Java 通过私有标准输入输出收发本次请求。任何调用须匹配项目的读写授权。运行时按目录句柄逐级定位，拒绝符号链接、路径穿越和隐藏文件。写入通过同目录原子提交保留已有内容。调用返回值只交给已授权的服务端调用者，文件不会随列表自动读取，也没有到模型或远端存储的转发。

Gradle 默认使用本机 Cargo 构建 `summer-runtime-helper`，打入应用资源。运行时首次使用时解压至用户私有临时目录，管理员也可通过 `SUMMER_RUNTIME_HELPER` 指定本机可信可执行文件的绝对路径。发布双架构镜像前运行 `sh summer-client/build-helpers.sh` 并在 Gradle 构建中传入 `-PsummerRuntimeHelpersDir="$PWD/build/summer-runtime-helpers"`。以 `docker build -t summer-client:local summer-client` 准备可选的 Linux 文件机集成测试镜像。

同机 Spring 装配默认关闭。下例配置由文件机的部署者维护，并应使用当前设备的运行时标识、专用目录和已认证主体标识。

```yaml
summer:
  development:
    local-files:
      enabled: true
      runtime-id: "86627741-18ba-4ed5-95f9-6e854e0574a1"
      grants:
        - enterprise-id: "example-tenant"
          project-id: "d73f69b3-4105-4d83-b129-aa9dbf3ac6a1"
          root: "/srv/summer-projects/example"
          readers: ["example-reader"]
          writers: ["example-writer"]
```

### Summer Client 项目文件与同步

[客户端安装和配置](../../summer-client/README.md) 包含文件代理、同步和菜单栏操作。项目「更多操作 → 项目文件」的请求位于 `/api/v1/enterprises/{enterpriseId}/agent-executions/projects/{projectId}/files`。服务端优先核对当前用户已保存的项目。无记录时按智能体页面的实时 Codex 项目清单解析，沿用 ProjectFiles 的成员、运行时、授权和存储库路由校验。初始化 57 从项目目录浏览权限复制读取接口绑定，从保存项目权限复制上传绑定。已有角色分配保持不变。

主运行时可将 `summer.development.execution.remote.projects` 设为 `"*"`，让绑定的桌面账号看到已授权工作区中所有 Codex 项目及对应的会话。如需跟随客户端目录，在主运行时同时将 `summer.development.execution.remote.roots` 设为 `"*"`。按 Codex 返回的顺序选取首个有效目录，执行时重新确认运行时、项目 ID 和目录归属。此选项仅作用于已授权的 Codex 项目，不扩大普通工作区或其他运行时的权限。固定目录、固定 ID 和空名单保持原语义。动态项目的版本为 0，访问文件不会创建数据库记录。正式导入后保留 Summer 项目 ID 和 Codex 来源 ID，按同一来源合并展示。目录同步接口 `/mapping` 仅接受已保存的项目。

桌面端开启「提供项目文件访问」后，运行时以 --project-files 启动，在 TCP 握手中声明 projectFiles。服务端认证成功后，将该能力绑定到本次连接和凭据。已获项目接口和运行时使用授权的用户可访问所属项目，无需另授运行时管理权限。云端项目仍优先使用原仓库和已有成员权限。

服务端通过已有执行连接调用 summer/projectFiles，发送已解析的目录、操作和相对路径。客户端只允许执行目录内的真实项目路径，复用 Rust 目录句柄、文件安全检查和仅新增写入。上传内容编码后按 4 MiB 分片，前置片通过 summer/projectFiles/chunk 逐片确认偏移，最后一片随操作发送。文件访问不开启模型会话，不启动独立代理。客户端拒绝或直连失败时不转交旧代理。

旧版独立文件代理启用 `codexProjects` 策略后，服务端在文件任务参数中附带 Codex 来源 ID、所选目录的 SHA-256 和工作区写入状态。代理按本机策略核对租户和桌面账号，逐次调用本机 Codex 的 `project/read`，只打开范围内与摘要匹配的真实项目目录。目录摘要仅用于核对目录选择。云端授权及独立文件授权优先，拒绝时不回退。动态授权只支持列表、预览、下载和有权限的新增文件，不创建或修改绑定记录。

| 请求 | 用途 |
| --- | --- |
| GET 根路径，选填 folder | 目录元数据 |
| GET /preview，传 key | 最多 64 KiB 文本及元数据 |
| GET /read，传 key 和 offset | 按偏移读取最多 64 KiB |
| POST 根路径，multipart file 和可选 folder | 新增文件，同名报冲突 |
| GET /mapping | 当前用户保存的目录映射，不读取会话和模型 |

同步独立使用授权用户的文件管理器接口。已有 download 接口可传 `digestOnly=true`，按原下载权限核验后只返回 204 和 `X-Summer-SHA256`。上传沿用原分片上传 ID、偏移和仅新增语义。配置映射不会自动开始同步，客户端在版本冲突时保留两端数据。文件代理的运行时凭据不能代替用户管理存储库。

### 兼容独立文件代理

业务代码注入 `ProjectFiles`，通过已登记的运行时执行文件操作。同机适配器仍可通过 `localProjectFiles` 限定名显式注入。

用现有运行时登记流程取得运行时 ID 和报到凭据。在文件机使用 Summer Client 0.4.0 或更高版本及原有项目授权配置和私有凭据文件。每个运行时仅启动一个文件代理。Rust 客户端无需 Python。同机适配器和远端文件代理复用同一 Rust 库。

```sh
summer-client files /etc/summer/project-files.json
```

```json
{
  "server": "https://summer.example.org",
  "runtimeId": "86627741-18ba-4ed5-95f9-6e854e0574a1",
  "tokenFile": "/etc/summer/runtime-token",
  "localDirectory": "/srv/summer-projects",
  "grants": [
    {
      "enterprise": "example-tenant",
      "project": "d73f69b3-4105-4d83-b129-aa9dbf3ac6a1",
      "root": "/srv/summer-projects/example",
      "readers": ["example-reader"],
      "writers": ["example-writer"]
    }
  ]
}
```

`server` 为 HTTPS 源，使用私有 CA 时可配置 `caFile`。根目录和凭据由文件机部署者提供。Spring 校验当前租户成员、运行时归属及令牌的读写范围，文件机按租户、项目和主体复核授权。任务中只包含相对路径和本次操作参数。

可选的 `localDirectory` 指定 Agent 本机已有的绝对工作目录。Agent 启动时进入该目录，并在常规报到时发送 `{"localDirectory":"/srv/summer-projects"}`。旧配置和旧报到字段 `defaultFilePath` 仍可读取。空正文报到保留已有目录。手动配置的目录优先于后续上报。文件访问继续按每个项目的 `grants[].root` 和成员授权校验。

在「智能体 → 运行时管理 → 管理连接」可查看运行时本机目录及已绑定的存储库名称和路径，例如「项目库 /研发」。点击「编辑配置」可修改本机目录，有相应平台权限时还可选择存储库和目录。选择「不绑定存储库」只解除运行时的目录映射，保留本机目录和文件。清空本机目录前，需同时解除存储库和 App Server 绑定。

文件代理沿用 `POST /api/v1/public/runtime-connections/{runtimeId}/check-in` 和现有 Bearer 凭据。传统报到返回 204。已绑定 App Server 的运行时在普通报到返回 410，代理继续单独认证并领取文件任务。代理携带 `X-Summer-Project-Files: 1` 领取请求，凭同一运行时凭据和 `X-Summer-File-Request` 回传结果。文件结果以二进制媒体类型传输，并设置禁止缓存。凭据轮换和停用会清除该运行时尚在服务器等待的请求。文件机已领取的请求可能已经修改文件，超时后先核对结果，服务端不会自动重放。

项目文件请求不使用 Redis。多实例部署需将请求路由到持有该运行时连接的实例。兼容独立代理时，网页请求、代理领取和回执也须落在同一实例。旧代理最多等待 2 秒领取，已领取后最多等待 30 秒返回结果。请求结束后释放内存，拒绝迟到或重复回执。

### 绑定文件管理器的现有存储库

有文件存储库管理权限的用户在「文件存储库」中打开共享 S3 仓库的「项目文件授权」。新增授权时选择客户和该租户已登记的运行时（个人客户仅限本人，企业客户沿用存储库管理权限），填写任务开发服务使用的项目 UUID，并选择只读和可读写成员。授权保存在各实例共用的数据库。部署需要现有运行时登记表和 Flyway 迁移 `V1_0_5__project_file_grants.sql`。如果曾使用试验版 YAML，升级前请记录原绑定，并在新版管理界面按原项目 ID 和仓库重建授权。

仓库绑定首次保存后固定，避免修改权限时改变文件存储位置。清空授权成员可撤销项目访问，云端文件保留。项目文件服务通过 [`FileStorageService`](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/storage/FileStorageService.java) 使用现有文件管理器登记的驱动、地址和凭据。对象位于 `summer-project-files/<租户>/<运行时>/<项目>/`，添加同名文件时返回冲突。未绑定项目继续在原文件机执行。首次绑定云端仓库后，项目使用云端目录，本地文件保留在原位置。

## Java 调用契约

| 方法 | 语义 |
| --- | --- |
| `provider()`、`capabilities()` | 返回提供方及可选能力。执行页对当前运行时能力和账号授权取交集。 |
| `execute(request, onEvent, target)` | 服务端校验租户、成员和运行时授权后传入 `Target`，包含运行时 ID、最大并发数、工作区可写设置和已核实的来源项目。 |
| `execute(request, onEvent)` | 接收一次指令并返回异步终态，按顺序通知 `onEvent`。`resumeSession` 为空时新建会话，存在时恢复原会话并提交新一轮指令。 |
| `respond(runId, interactionId, reply)` | 对本次执行的指定待处理事项提交一次审批或答案。 |
| `interrupt(runId)` | 请求中断本次执行。是否中断以 `execute` 返回的终态为准。 |

- 任务服务生成并保存 `runId`，随后提交执行。同一任务可以先后运行多轮，每轮新建 `runId`，后续轮次可复用 `SessionRef`。会话引用由 `provider` 与运行时会话 ID 组成，Java 业务记录还需绑定所属租户、任务、工作区、执行节点和运行时配置。
- `execute` 返回前登记 `runId`。请求格式错误、重复提交或会话正在执行时可以同步拒绝。登记成功后，启动和运行故障通过 `RunResult` 返回。回调可能在该方法返回前收到事件，调用者应在调用前准备好接收事件所需的数据。`timeout` 从登记起计算，涵盖启动、模型运行和等待交互。接口字段使用非空值，`Optional.empty()` 表示缺省。
- 每次执行的事件序号从 1 开始。适配器一旦得到会话标识，就在该执行的其他业务事件前发出 `SessionBound`，任务服务应尽快保存它。进度回调按执行串行派发，和协议读取线程隔离。适配器使用有界缓冲，消费者滞后时应停止接收该执行的新事件并请求中断，报告 `EVENT_DELIVERY_FAILED`，同时保留终态未知的可能性。终态只交付一次，交付后停止发事件。
- `TextDelta` 按 `messageId` 拼接。`StepChanged` 传递经脱敏的动作摘要和步骤状态。模型回复和工具步骤仅作为进度与结果证据，任务是否达到验收条件由任务服务判定。
- `InteractionRequested` 给出原子处理的 `interactionId` 和到期时间。审批只接受 `APPROVE_ONCE` 或 `DENY`。问题按 ID 校验全部答案，选项必须来自请求，选项个数和自由输入须符合对应问题约束。供应商协议要求的题目原文和选项标签由适配器回填。到期时按运行时协议拒绝或撤销，执行结束时关闭仍待处理的交互。`InteractionClosed` 记录已答复、到期或撤回。
- 控制回执 `ACCEPTED` 表示控制消息已交给协议对端，或已在尚未送出指令时应用。保有已提交的控制记录时，相同控制返回 `ALREADY_APPLIED`，冲突响应返回 `CONFLICT`。仍可识别的超期交互返回 `EXPIRED`。其余未知或已关闭的目标返回 `INACTIVE`，无效响应返回 `INVALID_RESPONSE`。写入状态无法确定时返回 `DELIVERY_UNKNOWN`，保留原关联记录等待核验。
- `RunResult` 使用 `SUCCEEDED`、`FAILED`、`INTERRUPTED`、`TIMED_OUT` 或 `UNKNOWN`。触发超时后先发中断，确认此次执行停止后才记录 `TIMED_OUT`。若先收到正常终态，采用该终态。提交指令后失去连接且无法核实终态时，记录 `UNKNOWN` 并保留失败原因。运行时正常结束可带 `finalText`，失败信息只存脱敏摘要。

## Codex App Server 适配

`CodexAppServerRuntime` 默认每轮启动一个进程，同一受管配置复用会话存储。桌面共享模式则为每轮建立独立连接，由同一个本机 App Server 管理线程。续接前通过 `thread/read` 校验线程工作目录。已加载的线程会保留原连接的配置，Summer 在 `turn/start` 显式传入本轮沙箱、审批策略和审查者。


| 阶段 | 协议映射 |
| --- | --- |
| 连接 | 独立模式启动 `codex app-server --listen stdio://`，使用 UTF-8 JSONL。桌面共享模式通过 Unix 套接字连接已运行的 Codex 守护进程，使用 WebSocket JSON-RPC。两种方式都在 `initialize` 响应后发送 `initialized`。 |
| 新建与续接 | 使用 `thread/start` 或 `thread/resume`，把 `thread.id` 保存到 `SessionRef`。新建线程使用 `ephemeral: false`。用 `turn/start` 提交指令并关联 `threadId` 与 `turn.id`，服务端通知可能先于调用响应到达，按线程和轮次关联。 |
| 进度与结果 | `item/agentMessage/delta` 映射为文本增量，`item/started` 和 `item/completed` 映射为步骤进度。按 `turn/completed` 的 `completed`、`failed` 或 `interrupted` 收敛终态，从完整的助手消息取得结果文本。 |
| 审批 | 处理 `item/commandExecution/requestApproval` 和 `item/fileChange/requestApproval`。按原 JSON-RPC 请求 ID 回复用户选择的 `accept` 或 `decline`，追踪 `serverRequest/resolved`。工作区可写时，追加外部踩坑日志从工作区发起单次提权命令。页面向当前操作者展示完整命令（含多行脚本），可选择「允许一次」或「拒绝」。日志目录保留在沙箱可写范围之外。受管网络请求显示协议和目标主机。文件修改显示操作和路径。只读模式、外部命令工作目录和会话级目录授权仍会拒绝。 |
| 提问 | 启用并验证实验能力的配置可处理 `item/tool/requestUserInput`，按其问题 ID 回传答案。其他服务端请求由适配器使用相应协议明确拒绝或返回不支持，避免挂起。 |
| 中断 | 以确定的 `threadId` 和 `turnId` 调用 `turn/interrupt`，等待 `turn/completed`。若中断请求先于轮次 ID，在适配器内记录待中断状态。 |

[Codex App Server 协议](https://learn.chatgpt.com/docs/app-server#protocol) · [审批和用户输入](https://learn.chatgpt.com/docs/app-server#approvals)

## Summer Client 执行协议

[客户端配置](../../summer-client/README.md#连接-claude-code-或-deepseek-harness)使用受管 TCP 直连或网络转发。启动服务端的 `summer.development.execution.remote` 配置，启用 `managed-rathole`。既有主运行时、HTTPS/SSE 和未声明类型的旧连接沿用 Codex 语义。Flyway 1.0.38 为平台字典增加 `deepseek_harness`，在原生效快照上生成新版本，保留旧版、草稿与停用状态。

| 能力 | Codex App Server | Claude Code | DeepSeek Harness |
| --- | --- | --- | --- |
| 登记与握手类型 | `CODEX_APP_SERVER` | `CLAUDE_AGENT_SDK` | `DEEPSEEK_HARNESS` |
| 原生协议 | App Server JSON-RPC | 双向 stream-json | ACP v1 JSON-RPC |
| 文本、工具步骤、单次审批、中断、续聊 | 支持 | 支持 | 支持 |
| 模型与推理强度 | App Server 模型清单 | CLI 初始化清单及其支持的档位 | ACP 配置选项及模型对应档位 |
| 运行时限额 | `account/rateLimits/read` | `get_usage` 返回的套餐窗口 | ACP 0.4 未提供 |
| 图片输入 | 按模型开放 | 仅文本 | 仅文本 |
| 权限策略 | 按部署和账号授权 | 请求批准 | 请求批准 |
| 导入项目目录 | 绑定账号的 Codex 项目 | 已授权的 Claude 项目 | 已授权的 DeepSeek 工作区 |
| 桌面会话历史 | 绑定账号 | 不开放 | 绑定账号，限授权执行目录内的 Harness v4 会话 |
| 分支、推荐提示词 | 绑定账号 | 不开放 | 不开放 |

在「设置 → 从运行时导入项目」中，Codex 沿用桌面项目清单。其他运行时通过已有的项目目录读取接口指定 `runtimeId` 和 `projectCatalog=true`，与用 `localDirectory` 浏览普通文件夹的请求互斥。Summer Client 在执行主机读取 Claude 的 `.claude.json` 项目记录及 `.claude/projects/*/sessions-index.json` 索引，或 DeepSeek 的 `.dsh/storages/workspace.json` 活动工作区。客户端只返回执行目录授权内的真实项目路径。没有符合条件的项目时显示空列表，默认执行目录和其子目录不会自动列为项目。

导入只保存目录映射。位于默认工作区之外的项目在保存和执行时都会重新核对原生清单中的完整路径，不开放父目录或其他同级目录的浏览权限。更新前的客户端若不支持项目清单查询，需更新并重连相应运行时。

DeepSeek Harness 0.4 的活动工作区以 `defaultEnvironmentId` 关联环境。客户端只采用该环境的 `resources` 中类型为 `dir` 的已授权路径。没有环境引用的旧版工作区继续读取 `path`。

### 模型与推理强度

Codex 按运行时分页读取 `model/list`。页面使用接口给出的模型名、顺序、`supportedReasoningEfforts`、`defaultReasoningEffort`、`serviceTiers` 和 `defaultServiceTier`。已知强度显示中文名称，新增档位直接显示原始标识。配置中的模型或强度只有在清单中仍然有效时才作为默认值。切换模型、运行时或更新清单后，页面重新核对当前选择，服务端在提交前按目标运行时复核。

多条 Codex 连接在执行索引的 `runtimeModels` 中按运行时 ID 分别提供清单，旧版 `models` 字段继续保留。正常读取后缓存两分钟，读取失败时沿用同一连接上次成功的清单，短暂等待后重试。远程执行连接更换后重新读取。只有标准和加速可选时沿用加速开关，出现其他服务等级时使用服务等级选择器。标准速度使用协议约定的 `default`，其他等级按返回的 ID 作为 `serviceTierForTurn` 发送。

Claude Code 和 DeepSeek Harness 在选中运行时后通过 `GET /api/v1/enterprises/{enterpriseId}/agent-executions/runtimes/{runtimeId}/models` 单独读取清单。初始化 63 继承执行列表接口的现有授权，读取时复核租户、成员、运行时授权及在线状态。完整清单按连接缓存两分钟，连接重建后失效。如果仅返回一个没有推理档位的模型，缓存缩短到三秒，页面自动复查一次。

选择模型后只显示它支持的推理强度。没有指定模型或强度时由客户端决定。旧客户端无法提供清单时，页面允许重试加载或使用运行时默认值。提交时服务端校验模型与档位组合，客户端在发送提示词前核对原生响应。配置变更导致选择失效时拒绝执行。

- Claude Code 从 `initialize` 结果读取 `models` 和 `supportedEffortLevels`，探测时禁止会话持久化。执行使用独立的 `--model` 和 `--effort` 参数。
- DeepSeek Harness 使用临时会话存储查询模型，按 ACP 返回的完整模型标识读取对应的 `reasoning_effort`。新建和续聊都先通过 `session/set_config_option` 核实模型，再核实强度。清单查询不发送提示词。

客户端在原 TCP 握手中声明 `provider`。服务端核对凭据、连接和登记类型，再把可选能力放入 `runtimes[].capabilities`。类型不符拒绝连接。不同运行时可共享端口，各自使用独立凭据和命令序列。连接在线只说明桥接可用，模型登录和计费由执行主机的客户端处理。

[ClientAgentRuntime](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/development/ClientAgentRuntime.java) 和[原生适配器](../../summer-client/src/runtime/agent/mod.rs)用一个独立 `channel` 处理一轮。保留原有 `open / frame / close`、序号去重和重连回执。下表各方法使用 `summer/agent/` 前缀。浏览器仍通过 Summer 的原有 HTTP 和 WebSocket 接口操作。

| 帧 | 数据与约束 |
| --- | --- |
| `projects` | 空参数，返回 `directories`。仅查询当前提供方的项目元数据，不启动模型或传输会话。 |
| `history` | DeepSeek 专用。空参数返回会话摘要，指定 `sessionId` 返回可见文本轮次。客户端核对原生记录中的目录，调用方不能指定文件路径。 |
| `models` | 请求 ID 为 1，空参数。返回 `options` 与 `defaultModel`，仅传递模型、显示名和推理强度元数据。 |
| `rateLimits` | Claude Code 专用。请求 ID 为 1，空参数。在禁止会话持久化的查询中调用 `get_usage`，设置 `skip_behaviors=true`。只返回套餐类型、窗口和重置时间。 |
| `run` | 请求 ID 为 1。`provider`、`cwd`、`workspaceWrite`、`prompt` 和可选 `sessionId`、`model`、`effort`。客户端核对实际路径和本连接见过的会话，DeepSeek 还可恢复经本机历史核验的原会话。服务端不能下发任意程序、参数或 MCP 配置。 |
| `session`、`text`、`step` | 依次绑定原生会话、追加可见文本和更新工具状态。不得将其他会话或原生协议原文直接送入页面。 |
| `approval`、`resolved` | 每个审批分配 UUID。回答只包含原请求 ID 和 `result.allow`。可写部署允许批准一次，超时、只读或信息不足时拒绝。 |
| `interrupt` | 通知客户端取消。收到指令回执不代表已经停止。 |
| `run` 的响应 | `result.status` 为成功、失败、中断或未知。连接丢失或无法核实结果时保留 `UNKNOWN`，禁止自动重新提交。 |

Claude Code 使用 `claude -p --input-format stream-json --output-format stream-json`，开启受限模式，禁用自动加载 MCP，工具限于读取、查找和可写部署的编辑、写入。结合 `stream_event` 与完整文本去重，保存 `session_id` 并通过 `--resume` 续聊，使用控制请求处理审批和中断。参阅 [Claude Code CLI](https://code.claude.com/docs/en/cli-reference)。

DeepSeek Harness 使用 `dsh --profile acp`，显式传入只读或工作区写入模式。校验初始化响应和恢复能力后，调用 `session/new` 或 `session/resume`，接收 `session/update` 和 `session/request_permission`。只选择一次性允许或拒绝，取消使用 `session/cancel`，以 `session/prompt` 的 `stopReason` 判定终态。参阅 [DeepSeek Harness ACP](https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/acp/acp/README.zh.md)。

DeepSeek Harness 0.3.0-rc.5 在模型明确失败时也可能返回 JSON-RPC 错误 `-32603`。客户端识别明确的 `turn failed` 终态，缺少模型凭据时返回 `FAILED` 和 `failureCode=AUTHENTICATION_FAILED`。服务端只显示固定提示，不透传原生错误。其他无法判定是否执行的提交仍为 `UNKNOWN`，不自动重发。配置排查见[客户端说明](../../summer-client/README.md#连接-claude-code-或-deepseek-harness)。

DeepSeek Harness 0.4 的 ACP `session/list` 仅提供会话标识和目录。Summer Client 从 `~/.dsh/sessions` 下的 `session.v4.jsonl.zstd` 提取标题、最后提问时间、用户消息和可见回答，按 `storages/workspace.json` 中的工作区、会话归属和归档记录分组。空会话、子智能体、系统上下文和推理内容不进入列表或详情。仅配置的桌面账号可通过已授权的在线运行时读取。工作区通过运行时和目录匹配已导入项目，其他历史列在「未分组」。同名会话按运行时和完整原生标识区分。服务端重启后由列表重新建立映射，续聊沿用原目录和原生标识。

收到本轮结果后，若 ACP 声明支持 `session/close`，客户端等候关闭回执，最长两秒，给 Harness 留出写入会话索引的时间。超时或关闭失败保留原轮次结果，不重发提示词。Summer 不直接改写原生工作区或会话文件。

Claude Code 的会话列表沿用 Summer 内存会话，客户端只恢复本连接在原工作目录打开过的会话。服务端重启后不导入外部历史，客户端进程重启或连接重置后需新建会话。项目文件读写仍由独立的文件授权决定。

## Summer 接入边界

1. 在 `summer-manage-server` 通过专用任务开发服务调用接口。运行时管理模块负责登记与连接状态。后续服务接入可沿用 `TaskProgressEventService` 的持久化进度与 SSE 回放模式。接入现有调度执行前，先明确 `UNKNOWN`、中断和超时在任务层的状态及恢复规则，避免把普通失败的自动重试继承到已运行的开发指令。
2. 启动前按活动租户、任务和运行时配置解析工作目录，确认真实路径仍位于获准的工作区内。部署为各执行环境配置运行凭据和进程权限，凭据经受控环境传给适配器。调用者使用已登记的配置，不能从任务请求传入可执行文件、凭据或任意沙箱参数。审批前重新检查当前主体、任务归属及权限。
3. 同一会话一次只执行一轮。同一运行时下，不同会话可在相同工作目录中并发执行，受运行时最大并发数限制。未绑定运行时、跨运行时或目录互为父子时，重叠工作区仍串行使用。收到断线时用运行时原有会话历史、已记录的轮次和工作区状态核验。会话依赖原运行时的持久化数据，重新连接必须能访问同一份已授权会话存储。恢复会话后的下一条指令是新的执行，已经发出的旧指令不能自动重放。需要另一种运行时接续时，新建会话并显式提供任务上下文。
4. 每次任务开发执行记录工作区起始提交标识、结束差异和已有检查结果。Java 负责关联记录与结果，修改文件和运行项目检查由适配后的运行时执行。业务服务按任务约定验证差异与检查结果。

## 适配器验收

- 固定运行时版本，覆盖新会话、恢复、顺序事件、审批同意和拒绝、重复或超期控制、中断与正常结束竞争，以及指令已送出后断线。Codex 的实验提问按启用配置单独验收。
- 两端分别使用临时 Git 仓库，给同一条最小开发任务，通过 Java 入口检查工作区差异、命令退出、最终文本和续接原会话。再验证越权路径与跨租户会话拒绝。
- 2026-12-07 核对基线为 Codex CLI `0.154.0` 和 TypeScript Agent SDK `0.3.337`。已生成并检查 Codex 协议和本机 `initialize` 回执，已检查 Claude npm 包公开类型声明。
- 2026-12-25 在本机 Claude Code 2.1.274 和 DeepSeek Harness 0.3.0-rc.5 上验证双向连接和两轮续聊。模型接口使用本地测试响应，未向付费服务提交任务。

## 本地验证命令

```sh
SUMMER_CODEX_BINARY="$(command -v codex)" ./gradlew :summer-manage-server:test \
  --tests '*ProjectFilesServerTest' \
  --tests '*CodexAppServerRuntimeTest' \
  --tests '*CodexAppServerLiveTest'
```

项目文件测试通过实际 Spring 服务端 Bean 调用文件运行时，使用临时目录覆盖创建、重新打开、添加、列表、预览、读取、越界拒绝和并发同名添加。Codex 协议测试以独立进程模拟 App Server，覆盖审批、中断、超时和断线。启用 `SUMMER_CODEX_BINARY` 时，集成测试从 Java 入口运行真实 App Server，在临时 Git 工作区通过环回模型夹具验证新建、流式输出、终态和跨进程续接。夹具不使用外部模型凭据。


共享部署夹具使用临时 MySQL 和 RustFS 容器。独立文件代理通过 HTTPS 连接提交文件请求的同一个实例。RustFS 用例在一个实例创建及上传，由另一个实例列表、按区间读取，并在两个实例并发写入时验证同名冲突。

```sh
SUMMER_PROJECT_FILES_SHARED_TESTS=1 SUMMER_FILE_WORKER_DOCKER_IMAGE=summer-client:local \
  ./gradlew :summer-manage-server:test --tests '*RuntimeProjectFilesHttpTest'
```

## 智能体页面

### 运行时使用授权

在「智能体 → 运行时管理」选择一条连接的「使用授权」，搜索并选择本企业用户或用户组后保存。两种授权取并集。成员退出一个组后，直接授权和其他组的授权仍然有效。停用成员或账号会暂停使用，移出企业名单会清除个人授权。清空两个选择框并保存即可撤销该运行时的全部使用授权。

Flyway 1.0.30 为已有和新建运行时启用空名单。升级后，管理员需为原使用者配置授权。运行时管理权限、桌面账号配置及项目文件授权均不自动授予使用权。管理员可以管理未授权给自己的连接。初始化 58 将原有编辑配置接口的权限绑定复制到读取和保存授权名单的接口，沿用 `enterprise.agent-runtimes.write`。不改变角色分配。

使用智能体仍要求执行权限。运行时列表、项目、会话、后续轮次、实时更新和项目文件操作都按当前租户成员及组关系核验。撤权阻止后续请求，不主动中断已发到运行时的任务。设备凭据继续用于连接，项目文件仍须通过原有项目读写校验。远程共享运行时的其他授权成员可新建和续接自己的网页会话，不能因此浏览桌面历史、导入桌面项目或取得完全访问策略。运行时共享连接器的工作环境和 Codex 账号，授权时应核对工作目录范围。

### 运行时限额

「智能体会话」顶部运行时栏在选中运行时后自动读取限额。每个窗口对应一个菱形圆环，弧长表示剩余比例。点击圆环查看各窗口的数值、重置时间及手动刷新入口。页面可见且有额度数据时每分钟更新，窗口重置或页面重新可见时重新读取。切换运行时取消原请求并清除旧值。查询调用 `GET /api/v1/enterprises/{enterpriseId}/agent-executions/rate-limits?runtimeId={runtimeId}`，仅无运行时绑定的单工作区可省略 `runtimeId`。初始化步骤 65 一次性继承执行列表接口的现有权限绑定。读取前检查租户、智能体使用权限、运行时授权及在线状态，返回前复核授权。共享成员可查看窗口，套餐、余额和可用重置次数仅返回给绑定的桌面账号。

服务端按连接短暂缓存五秒，窗口重置和连接更换后重新查询。响应禁止 HTTP 缓存。Codex 使用[限额查询](https://learn.chatgpt.com/docs/app-server#6-rate-limits-chatgpt)，只请求默认账号并跳过重置凭据明细，合并 `rateLimits` 与 `rateLimitsByLimitId`。显示名称依据 `windowDurationMins`，300 为 5 小时，10080 为每周。Claude 的 `get_usage` 直接给出已用百分比。两种来源均按 `100 − 已用百分比` 计算剩余比例，`resetsAt` 统一为 Unix 秒。缺失的窗口不补零，查询失败不影响发送指令。会话上下文和执行并发单独展示。

### 执行环境

顶部业务菜单「智能体 → 智能体会话」使用独立的「使用智能体和查看自己的会话」权限，OAuth scope 为 `enterprise.agent-execution.run`。本版本调用管理服务所在执行环境的 Codex App Server。由部署者在专用执行环境配置以下 Spring 属性，使用该企业获准访问的工作目录和专用 Codex 账号环境。

| 属性（前缀 `summer.development.execution.`） | 内容 |
| --- | --- |
| `enterprise-id` | 允许使用此工作区的企业 ID |
| `workspace` | 受管项目目录的绝对路径 |
| `executable` | 已安装 Codex 可执行文件的绝对路径 |
| `codex-home` | 已配置模型和认证的专用 Codex 目录，须位于工作区外 |
| `workspace-write` | 默认 false。启用后可在执行页为下一轮选择权限策略 |
| `shared-app-server` | 默认 false。为配置的 `desktop-owner` 启用本机 Codex 守护进程，连接 `${codex-home}/app-server-control/app-server-control.sock` |

启用共享前，使用桌面客户端对应版本的 Codex CLI，以同一系统用户运行 `codex app-server daemon start`。Summer 后端和桌面客户端须在同一执行主机、使用同一 Codex 目录和私有套接字。客户端若仍启动独立的 stdio 进程，应继续使用默认配置。核对两端已连接同一守护进程后再启用 `shared-app-server`。连接失败时以实际错误结束本轮，防止启动另一个进程争用同一会话。

执行主机通过 `local-runtimes` 绑定由这台主机执行的 Codex 连接。每项的 `id` 是登记的运行时 UUID，`root` 是该连接获准使用的本机绝对目录，`owner` 可限定为一个 Summer 账号。设置 owner 后仍需满足运行时授权和企业执行权限。新会话在提交首轮时按选择的运行时 ID 读取「运行时本机目录」，该目录必须在对应的 root 内。执行页右上角可更改新会话的默认运行时。浏览器按当前账号和企业记住选择。首次进入或偏好连接不可用时，自动使用列表中的第一个可用连接。将鼠标放在「默认目录」上可查看该运行时的完整工作路径。已绑定连接离线、停用或路径不可用时无法用它创建会话。

新建及附件请求均可传 `runtimeId`。会话续接使用首轮固定的运行时和目录。已有桌面会话继续使用其原工作区。未配置任何运行时绑定的本机部署沿用原工作区配置。配置绑定后，未获授权的用户无法回退到默认工作区。

服务端按读取桌面历史的授权连接确定会话的 `runtimeId`。列表、详情和续接使用同一运行时，浏览器无需在续接时重新指定。新建与续接从启动时起共用该运行时的并发额度，结束后释放。仅未绑定运行时的部署显示独立的默认工作区额度。

桌面历史只对绑定的 Summer 账号开放。在同一个 Codex 主目录中切换登录账号后，绑定账号仍可查看并续聊已授权项目的历史。未关联项目的工作区会话继续按当前 Codex 账号筛选。切换设备、运行时或 Codex 主目录不会搬迁历史。共享运行时的其他成员仍只能使用自己的网页会话。

列表和按 ID 读取都核对运行时、Summer 项目绑定和实时 Codex 项目目录。优先按原生项目 ID 匹配，旧会话没有项目 ID 时按工作目录精确匹配。额外根目录还须在授权范围内。需要通过项目路径读取的会话带有 `projectHistory` 标记，首次续聊时网页同时提交项目 ID，服务端复核项目、原生线程和原目录后交给对应运行时。归档项目不能续聊。

Summer 按 Codex 的 `source` 识别持久交互会话（`vscode`、`cli`、`appServer`），交接工具创建的普通会话也能显示和续聊。旧协议缺少来源时，仅兼容原有的 Codex Desktop 和 Summer 客户端。临时会话、内部子任务、附属线程和非交互执行记录不进入列表，按 ID 读取时同样校验。桌面端持有写入权时可查看历史，释放后才能从网页续聊。

创建聊天分支时，历史截止到最近一个已结束的回合。另一个连接正在执行时，Codex 可能把最新回合报告为 `interrupted`，但没有结束时间和耗时。此时若仍有写入者，页面显示「客户端执行中」。首轮结束前不提供分支入口，后续回合执行中可从上一轮创建分支。已确认停止的回合可以作为分支起点，耗时为零也有效。创建分支不会中断原会话或发送草稿。

远程执行支持单独发送图片，也可以将文字与多张图片一起发送。通过输入框粘贴、拖入或选择 PNG、JPEG、GIF、WebP 图片，每轮最多 8 张，单张不超过 16 MiB，合计不超过 32 MiB。混入其他类型的文件会拒绝整次提交。本机执行保留原有的普通文件附件功能。

升级远程执行时，服务端和运行时主机上的连接器都要更新并重启。服务端通过原有附件接口接收文件，按所选运行时和当前轮次的连接调用 `summer/image/upload`。连接器确认每块的图片序号和字节偏移，全部收齐后将原图作为 `localImage` 交给 Codex。旧连接器拒收图片时，本轮不会启动。

Codex 桌面端按历史消息中的路径重新打开图片。连接器将原图保存在运行时主机的 `$CODEX_HOME/summer-input-images/<线程 ID>/<轮次目录>/`，仅当前系统用户可读写。每轮使用独立目录，同名图片按发送顺序编号。关闭连接时清理未提交或被 Codex 明确拒绝的图片。已提交的原图随会话保留，即使提交回执丢失也保留。手动删除原图会使引用它的桌面历史消息无法显示图片。

### 从系统消息打开会话

成功完成的任务会向提交账号发送系统消息。标题单行显示，鼠标悬停可查看完整标题。有执行页访问权限时，点击新通知的标题即可打开对应会话。Flyway 1.0.29 在系统消息表中保存所属企业、Summer 会话 ID 和与其不同的 Codex 线程 ID。执行页先在当前企业和账号的会话列表中匹配完整会话 ID，内存会话过期后可按完整线程 ID 打开已保存的历史。企业不符或会话不可用时显示提示。旧消息缺少可靠标识，保留文本，不提供跳转。

### 打开已发送的附件

已发送的图片优先展示已有缩略图。只有原图标识的历史附件先占位，进入可视区域后异步读取，点击可放大。文档仍在点击时下载后由本机打开。附件旁的下载按钮直接保存原件。服务端、网页和远程 Summer Client 都要更新，旧记录如果只有文件名而没有可验证的原件，仍只显示名称。

- Summer 网页上传的原件在会话暂存期内按所有者、轮次和上传内容摘要核对。重启或会话过期后暂存文件会被清理，远程发送并由 Codex 记录的图片仍可从对应的历史消息读取。
- 读取桌面输入图片时，连接器只接受对应消息的 `localImage`，校验文件归属、时间和图片签名。文本中的图片路径不能代替结构化记录。
- 桌面文档清单仅用于定位候选文件。带有桌面客户端标识的消息支持 Word、Excel、PowerPoint、PDF、文本、Markdown、ZIP 和 draw.io 文件。每次请求均由 Mac 显示具体文件，选择「仅允许本次」后才能读取。拒绝、20 秒内未确认、非 macOS 运行时或原件已丢失时无法读取。不会把整个目录加入授权范围。
- 沿用普通会话和项目会话的文件下载接口。`upload-` 标识只匹配服务端保留的上传批次，`input-` 标识按消息 ID、附件种类和序号计算 SHA-256。连接器在原线程和轮次内重新查找，浏览器不能传入磁盘路径。下载上限 100 MiB，不改变发送时的附件限制。

### 在会话里查看图片、交互预览和下载交付文件

在最终答复中提供 Markdown 链接，例如 `[下载讲稿](<output/中文 讲稿.txt>)`、`[下载原图](output/图.png)` 和 `![效果图](/Users/demo/设计/图.png)`。相对路径从会话工作目录解析。图片可使用工作目录外的绝对路径，无需导入图片所在目录或单独授权。普通文档仍限工作目录及其子目录。历史会话沿用同一套规则，需运行时在线、原文件仍在且没有变更。

同时支持 Codex 桌面端的 `:codex-file-citation{path="output/演示文稿.pptx" purpose="output"}`。按原始路径匹配，保留文件名中的空格、百分号和井号。`purpose="source"` 只显示引用名称，不提供下载权限。

- 图片支持 PNG、JPEG、WebP、GIF，单张上限 12 MiB。每张正文插图先在原位占位，进入可视区域后自动异步加载，最多同时加载 3 张预览。解码成功后原位显示，点击可放大，关闭大图后仍保留缩略图。单张图片加载失败可以独立重试。纯下载链接和单独的生图记录默认收起。点击「下载」直接保存。相同图片的正文插图与下载链接合并为一组操作。
- 交付文件支持 ZIP、TXT、SVG、draw.io、DOC/DOCX、XLS/XLSX、PPT/PPTX、PDF、MD/Markdown 和 HTM/HTML，单文件上限 100 MiB。普通链接和附件中的 SVG 和 HTML 只按附件保存。
- Codex 最终答复中单独一行的 `visualize` 引用在原位置展示交互预览。支持可选标题和 `mode="wide"`，常规宽度上限 736 px，宽屏上限 1024 px。预览进入可视区域后与图片共用加载队列。切换宽度或明暗主题保留当前交互。脚本只在独立的沙箱框架内运行。
- 点击聊天中的「下载」或文档附件名称，浏览器使用当前登录会话直接请求同源文件或图片接口。下载进度、取消和失败状态由浏览器管理，失败后可在聊天中重新点击下载。桌面输入文档仍需在 Mac 上逐次确认。

在普通会话及项目会话的详情路径下，图片仍使用 `GET …/turns/{runId}/images/{imageId}`。新文件下载使用 `GET …/turns/{runId}/files/{fileId}`。初始化 62 分别继承相应图片下载接口的有效权限绑定。截图和普通文件使用 `shot-` 或 `file-` 加 Markdown 目标去掉查询及片段、按 UTF-8 解码后的 SHA-256。浏览器不提交磁盘路径。摘要只用于匹配，服务端校验租户、项目、会话归属、详情与下载权限，运行时从已完成轮次的可见最终答复中匹配文件。用户输入、步骤说明和代码示例不能授权读取文件。

交互预览复用文件接口，标识为 `file-` 加 `visualize:` 与引用中原始绝对路径拼接后的 SHA-256。仅接受工作目录内或当前 Codex 主目录下 `visualizations/YYYY/MM/DD/<当前线程 ID>/` 中明确引用的 UTF-8 `.html`，上限 1 MiB。目录日期可早于当前轮次，仍须核对该文件的写入时间。网页和负责读取文件的 Summer Client 或同机文件工具均需更新。旧版读取端、离线或文件失效时显示预览不可用并支持重试。

远程执行用 `summer/image/screenshot` 和 `summer/image/next` 传输截图，用 `summer/file/read` 和同一连接的 `summer/file/next` 传输文档。每次传输最多 768 KiB 原始数据，后续块使用原始字节偏移。读取时逐级拒绝符号链接、隐藏文件、父目录穿越、硬链接和非普通文件，要求写入及状态变更时间在当轮内。macOS 打开文件可能更新扩展属性，若状态变更时间晚于该轮，仅在文件属于当前用户、创建与写入均在当轮且创建早于写入时允许读取。传输期间逐块检查大小、修改时间和状态变更时间。文件变更、超时或取消时关闭传输，浏览器只保存完整文件。服务端同机执行和远程客户端使用相同的 Rust 交付文件读取代码。

执行页侧栏和手机会话抽屉中的「置顶」「项目」「最近会话」默认展开。点击标题或聚焦后按 Enter、空格键，可单独收起或展开各组。收起后仍可创建项目、查看运行中数量和刷新会话。切换桌面与手机布局时保留三个分组的展开状态。

执行页按当前租户和账号列出项目。绑定桌面账号后，在已关联 Codex 的项目中选择「更多操作 → 置顶项目」，项目会移到顶部的「置顶」分组，默认展开最近 5 条会话。选择「取消置顶」可将项目移回普通列表。新建项目、置顶或取消置顶成功后，目标分组自动展开。纯 Summer 项目没有对应的 Codex 项目，菜单中不显示置顶操作。

置顶顺序由运行时所在设备的 Codex 桌面端保存。Summer 不再读取或保存浏览器中的置顶偏好，也不另存租户或账号的副本。App Server 的 `project/list` 提供项目清单，`project/move` 只调整普通排序。当前桌面版本没有项目置顶 RPC，服务端或连接器读取配置的 Codex 主目录下 `.codex-global-state.sqlite` 的本机项目映射和 `pinned-project-ids`。连接器只为允许的项目附带 `summerPinPosition`，执行页索引的 `pinnedProjectIds` 只包含当前用户可见的 Summer 项目标识。

`PUT /api/v1/enterprises/{enterpriseId}/agent-executions/projects/{projectId}/pin` 接受 `pinned` 布尔值，复核项目归属、桌面绑定、当前运行时授权和实时项目清单后，在事务中增删本机对应的一项。其他项目保留原序，重复置顶不改变顺序。远程连接器仅接受同一通道刚返回过且目录仍在授权范围内的项目。桌面设置属于客户端内部格式，客户端升级后应复核映射和读写兼容性。桌面应用若缓存了旧设置，可能需要重新加载。保存失败时页面保留原分组。

项目和最近会话中的未读结果用蓝点标记，运行中优先显示进度环。支持已读回执的 Codex App Server 在 `thread/list` 的 `readStates` 和 `thread/read` 的 `readState` 中提供未读位置和版本。仅在页面前台展示已结束的会话且列表、详情版本相符时，浏览器向 `PUT /api/v1/enterprises/{enterpriseId}/agent-executions/{chatId}/read-state` 提交 `expectedRevision`，通过项目路径读取的会话还需传 `projectId`。服务端按详情权限和来源核验后调用 `thread/readState/update`，只允许标为已读。写入失败保留蓝点。无 Codex 回执的 Summer 会话由服务端按成功轮次记录，生命周期与内存会话一致。系统消息的已读状态单独管理。

初始化 61 从保存项目和执行列表接口分别继承置顶和已读操作的权限绑定。远程运行时应同步更新服务端、前端和运行时连接器。未提供回执的旧版 Codex 无法显示桌面历史未读状态。

点击「创建项目」选择在线运行时、本机工作目录内的文件夹，以及用于同步的存储库目录。用户可采用运行时已配置的存储库映射，其他目录按文件存储库浏览权限选择。选中项目后点击顶部「新建会话」，首轮文本或附件请求携带 `projectId`，由服务端确定执行目录。编辑映射对之后新建的会话生效。移除项目后，现有会话仍可在「最近会话」中打开。

### 项目管理与归档

点击侧栏「项目」旁的列表图标打开「项目管理」。默认按当前运行时筛选，可查看全部或离线运行时的授权项目，按名称和目录搜索。项目行显示运行时、本机目录和会话数。自动发现的 Codex 项目先通过「配置同步目录」保存映射，随后可在 Summer 管理其状态。

| 操作 | 结果 |
| --- | --- |
| 归档 | 从普通和置顶分组隐藏，保留映射、会话关联及 Codex 置顶顺序。归档期间不通过该映射执行新轮次、修改映射或访问项目文件。 |
| 恢复 | 在「已归档」中选择恢复，沿用原项目 ID。后续操作仍校验当前运行时、目录与文件授权。 |
| 移除 | 确认后仅删除 Summer 的映射。保留本地和存储库文件，不删除原生项目或会话。符合自动发现条件的 Codex 项目可能重新出现。 |

[Flyway 1.0.39](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_39__archive_execution_projects.sql) 为已有映射设置 `archived=false`。归档与恢复复用 `PUT /api/v1/enterprises/{enterpriseId}/agent-executions/projects/{projectId}` 的保存权限。普通创建与编辑省略 `archived`。状态切换在原映射和版本字段之外传入 `archived=true` 或 `false`，不能同时修改映射。服务端锁定记录，校验归属、运行时授权与版本，状态变化后增加版本。运行时离线时仍可整理已授权项目。项目有正在执行的 Summer 会话时，归档与移除返回冲突。

创建和导入项目均不分配业务编号。升级至 [Flyway 1.0.32](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_32__remove_execution_project_code.sql) 前应停用仍依赖项目编码列的旧服务并备份项目表。迁移删除项目表的 `business_code` 列及其唯一索引，保留项目 UUID、Codex 来源标识、目录映射和共用发号表中的历史记录。

点击「智能体会话」页面工具栏右侧的「智能体设置」，可调整「推荐提示词」或选择「从本机 Codex 导入」。设置只显示当前可用的功能。

「推荐提示词」默认开启，偏好按浏览器、账号和企业保存。成功完成一轮后，页面通过 Codex App Server 的 `thread/sample` 从该轮上下文生成下一条用户消息建议。空输入框内可以预览建议，按 Tab 或点击提示可填入草稿，编辑后按原流程发送。按 Esc 可忽略本轮建议。已有草稿、待发送附件、执行中或没有合适建议时，输入框保留正常编辑行为。

采样使用当前 Codex 登录账号的客户端推荐配置。服务端优先原样传递 `prompt_with_schema`，该字段为空时按桌面端格式给 `prompt` 追加 JSON Schema，并使用配置中的推理强度。页面只接收采样结果中的 `suggestion` 文本。配置未启用、无法读取或模型不受支持时，本轮不显示建议。

执行页输入区的权限策略同时适用于文本和附件。在新会话中选择权限策略后，浏览器按账号和企业记住该策略。首次使用、保存的策略已不可用或客户端未传策略时，使用「请求批准」。在已有会话中选择权限策略会立即按会话 ID 单独保存，切换、刷新或重新进入时自动恢复。当前标签页优先重开上次查看的可用会话。运行中的轮次保持提交时的策略。服务端在派发前按当前账号和部署配置检查可选项。

| 页面选项 | Codex App Server 配置 | 行为 |
| --- | --- | --- |
| 请求批准 | `workspace-write / on-request / user` | 工作区内可写，提权请求由操作者允许一次或拒绝。只读部署继续使用只读沙箱。 |
| 帮我批准 | `workspace-write / on-request / auto_review` | Codex 根据风险评估请求，协议要求人工决定时由执行页处理。 |
| 完全访问权限 | `danger-full-access / never` | 使用执行进程的系统文件和网络权限。仅对可写部署中绑定本机桌面的账号开放。 |

页面显示当前主体在活动企业内的会话，可续发指令、查看输出和最近步骤、申请中断。每轮最多 10 分钟。页面历史由单个服务进程保存，已结束会话保留一天，服务重启后清除。多副本部署需将该企业的执行请求路由到同一个专用实例。运行时管理中的远端报到是独立协议。

### 最近步骤中的命令

相邻的工具操作在一行内分类计数，遇到进度说明、提问或反馈时另起一组。展开后按执行顺序显示各条命令和状态。只有一条命令时直接打开 Shell 面板。展开只读取已有记录，不会重新执行命令。

Codex 普通会话和项目会话沿用各自的详情 GET 接口及其授权。默认步骤响应和实时推送不附带 Shell 文本。浏览器按需传入 `stepsTurnId`，再选择以下一项查询参数。响应中的 `commands` 按步骤 ID 索引。

| 参数 | 返回内容 |
| --- | --- |
| `commandPreviews=true` | 该轮最近步骤的命令预览，每条最多截取 240 个字符，不含输出 |
| `commandStepId=<步骤 ID>` | 该条可见命令、运行时提供的合并输出和退出码。命令和输出分别截取前 16,384 和 65,536 个字符 |

超长文本以省略号标记。服务端过滤终端控制符，遮盖可识别的凭据和私钥。输出仍可能包含业务数据，请避免在命令和输出中写入敏感内容。

### 页面实时通信

页面通过同源 `/ws/v1/agent-executions?enterpriseId=<企业 ID>` 建立 WebSocket。反向代理需支持该路径的 Upgrade。连接使用登录会话，服务端按每个操作对应的已登记 HTTP 资源校验权限，按企业和用户隔离数据。每个文本帧承载一条 JSON-RPC 消息，沿用 Codex 省略 `jsonrpc` 字段的形式。参数和返回值采用 Summer 的会话、轮次和项目标识，不能把该地址当作通用 Codex 代理。

| 方法 | 作用 |
| --- | --- |
| `thread/list` | 启动列表与并发订阅，返回确认。首次快照和变更通过 `summer/session/index`、`summer/runtime/concurrencyChanged` 推送 |
| `summer/session/sync` | 使用 `threadId`、`turnId`、`revision` 和订阅 `token` 跟踪服务端执行。推送 `summer/turn/updated`、`item/agentMessage/delta` 和 `turn/completed` |
| `thread/read` | 跟踪外部桌面正在执行的会话。每条 `summer/session/detail` 保留上次的前 `prefix` 轮并替换其余轮次 |
| `thread/unsubscribe` | 取消当前详情订阅 |
| `turn/start`、`turn/interrupt`、`thread/fork`、`summer/approval/respond` | 发起文本轮次、中断、创建聊天分支、回应审批 |

服务端收到执行事件后合并约 45 毫秒内的更新。为发现外部桌面和运行时配置变化，同一用户在同一企业下的连接共享约 12 秒一次的索引核对，正在查看的外部活动会话约每 2 秒核对一次。浏览器首次读取详情、附件上传、项目管理和历史步骤仍使用 HTTP。隐藏页面释放连接，恢复时重新获取快照并订阅。连接不可用时沿用 HTTP 查询，断线不会自动重发写操作。

### 通过出站 HTTPS 使用 Mac 执行环境

Mac 上的报到脚本通过 HTTPS 443 主动连接 ECS。`POST …/check-in` 每 30 秒更新运行时状态。启用执行时，脚本打开 `GET …/codex/commands` 的 SSE 响应接收指令，并用 `POST …/codex/events` 批量回传 JSON-RPC 响应、事件和指令确认。三个端点都使用该运行时的 Bearer 凭据。短时重连沿用执行连接，ECS 重发未确认的指令，Mac 按序号去重。ECS 同样按序号去重事件，可在 POST 响应丢失后接收同一批次的重试。执行连接失效或任一进程重启后，不自动重发上一连接的执行指令。脚本通过 `stdio` 与本机 Codex App Server 交换 JSON-RPC，使用本机 Codex 账号和会话库。

ECS 的属性都使用 `summer.development.execution.remote.` 前缀。

| 属性 | 内容 |
| --- | --- |
| `runtime-id` | 运行时管理生成的 Codex App Server 运行时 ID |
| `enterprise-id`、`account` | 该连接的租户及桌面历史所属账号，使用运行时另需授权 |
| `workspace`、`roots` | 默认执行目录和其他获准根目录。`roots` 用逗号分隔 |
| `projects` | 对该账号开放的本机 Codex 项目 UUID，用逗号分隔 |

Mac 使用 `summer-client runtime report --watch --sse --execute-root <绝对目录>`，可多次传入 `--execute-root`，首个目录作为默认工作区。脚本在本机检查路径和项目范围。ECS 继续按租户和账号校验智能体执行接口权限。启用 `summer.development.execution.workspace-write` 后可使用工作区写入及审批。停用运行时或轮换凭据会断开执行连接。部署后从实际租户检查运行时在线、项目及历史，再新建会话并续聊，验证执行结果确实来自该 Mac。

本地开发也可使用相同的 HTTPS 报到与执行协议。在开发后端使用同一组 `remote` 属性，填入本地租户、账号和运行时 UUID。由环回 HTTPS 代理转发 `/check-in` 和 `/codex`，报到脚本通过 `--ca-file` 信任代理证书。两个环境使用独立的接入地址和凭据，验证都从各自的真实租户菜单发起。

### 通过本机 rathole 连接 Codex

请按 [Summer Client 运行时接入](../../summer-client/README.md#运行时和网络连接) 使用统一客户端。TCP 桥接和 HTTPS/SSE 共用执行、审批与文件处理。可选的成功归档参数为 `--upload-after-turn "$SYNC_CONFIG"`，在客户端内调用原有上传逻辑。

部署时在 `summer.development.execution.remote` 配置 `enterprise-id`、`account`、`runtime-id`、工作区以及 `rathole-port` 和 `rathole-key-file`。`runtime-id` 使用租户的运行时管理生成的 ID。Summer 连接环回转发端口，Mac 端通过 `summer-client runtime bridge` 转接本机 Codex stdio。两端的业务转发端口均绑定环回地址，主机之间使用 rathole。共享密钥和运行时凭据保存在私有配置中。运行时管理从实际执行连接读取在线状态，并记录最近一次通过认证的连接时间。rathole 绑定的运行时停用普通 `/check-in`，使用该路径的旧文件代理协议继续按原方式认证。

短时断开后，恢复连接会补发尚未确认的指令和事件。对已应用的序号进行去重。进程重启或连接租期耗尽后创建新执行连接，旧指令在新连接上停止重发。

### 通过已批准的配对使用多个 App Server

本机通过 `summer.development.execution.remote.managed-rathole` 启用配对管理。rathole 客户端共用 `/message`，每个 Codex 运行时在「运行时管理」中选择已批准的配对，设置运行时所在主机的环回桥接地址（例如 `tcp://127.0.0.1:18674`）和工作目录。桥接进程保留与 Codex 的 stdio 连接。

要在此部署显示「完全访问权限」，将 `summer.development.execution.remote.allow-full-access` 设为 `true`。客户端在「项目与权限」中勾选「允许完全访问」并保存、应用，或用 `--allow-full-access` 启动该运行时桥接。自 Summer Client 0.6.2 起，Mac 端新建运行时连接默认勾选此项，已有连接保持原配置。命令行可与 `--codex-projects` 同时使用。服务端默认关闭。只有可写部署的绑定账号可以选择此策略，启动会话和执行轮次仍校验运行时、工作目录及会话归属。选用该策略后，执行进程可使用本机账号的文件和网络权限，操作可超出项目目录。项目文件接口仍须单独开启。

添加或编辑时，表单先显示名称、运行时类型和最大并发数。类型在添加时选择，编辑时只读。Codex App Server 的网络配置位于表单末尾，可填写 Summer 可连接的环回 TCP 地址，也可选择已批准的客户端和现有 TCP 转发规则。页面回显规则的服务端地址并保存规则 ID。新增 Codex 运行时的工作目录沿用执行配置的默认目录。直接连接或使用已配置的转发规则时，桥接脚本用 `--direct` 和对应运行时凭据启动。

桥接进程在启动时用运行时凭据 `PUT /api/v1/public/runtime-connections/{runtimeId}/app-server-forward`，上报已登记的 `appServerAddress`。服务端为该配对和运行时创建一对 TCP 规则并分配环回转发端口，同一地址的重试返回原规则和版本。管理服务沿用 HTTP TOML 下发。Summer 按运行时选择独立命令和事件序列，短时转发断开可恢复原有序列。未批准或已停用的配对不参与执行。
