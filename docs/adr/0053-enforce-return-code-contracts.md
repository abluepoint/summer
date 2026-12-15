# ADR 0053　约束应用返回码、恢复动作与日志

决策日期为 2026-12-14，2026-12-15 补充决策依据与验收条件。状态为已实施。

本决策补充 [ADR 0052 的响应结构](0052-use-top-level-response-code.md)、[ADR 0009 的编号规则](0009-reserve-the-summer-error-namespace.md)和 [ADR 0020 的请求日志职责](0020-separate-http-request-logging-responsibilities.md)。

## 背景与决定

系统参数键重复和版本过期都返回 HTTP 409。前者需要修改键，后者需要读取新版本、核对草稿。仅凭 HTTP 状态，客户端无法选择正确操作。过去 Agent 执行接口还将资源不存在、执行中和运行时离线都归为 `10101`。多个场景同时返回 409 和 `10101` 时，调用方只能依赖易变的提示文案区分原因。

**HTTP 状态表达请求处理结果，顶层整数 `code` 标识稳定的业务语义，`recoveryAction` 提供下一步建议。** 客户端以实际 HTTP 状态和返回码决定流程，`message` 供人阅读。同一编号跨模块复用时，消息键、错误类别、默认 HTTP 状态和恢复动作必须一致。

## 1. 响应契约与适用边界

沿用 [ADR 0008](0008-use-a-default-unified-response.md) 确定的范围。Summer Common 定义 `ApiResponse<T>`，Summer MVC 负责普通业务值的一次包装和 HTTP 适配，Summer Security 复用同一错误结构。

统一 JSON 响应只含 `code`、`data`、`requestId`、`timestamp` 四个顶层字段。`requestId` 与 `X-Request-Id` 一致，`timestamp` 记录响应创建时间。

| 结果 | HTTP | 顶层 `code` | `data` |
| --- | --- | --- | --- |
| 成功且有正文 | 2xx | `10000` | 原始业务值或 `null`，允许业务字段名为 `error` 或 `code` |
| 失败且有统一响应 | 4xx、5xx | `10001`–`49999` | 只含 `error` 对象，其字段为 `message`、`recoveryAction`、`violations` |
| 无正文 | 204、205、304 | 无 | 无 |

OAuth/OIDC、Actuator、WebSocket、文件、字节流及 Range 响应保留各自协议。`@RawResponse` 可显式旁路包装，手动返回 `ApiResponse` 时仍需正确配对状态和正文。登出端点 `DELETE /api/v1/session` 成功返回空 204，会话存储故障返回空 503。已提交的响应禁止重写。异步任务的受理回执只表明请求已接收，最终结果由任务状态报告。

## 2. 编号与 HTTP 映射

失败码按类型分段。1 万段用于请求与参数错误，从 `10001` 开始。2 万段用于认证与权限，3 万段用于资源与业务状态，4 万段用于系统与依赖故障。客户端不能按万位推算 HTTP 状态。

| 业务场景 | 默认 HTTP | 返回码 | 恢复动作 |
| --- | ---: | ---: | --- |
| 通用参数缺失或类型错误 | 400 | 10003 | `CORRECT_INPUT` |
| 登录失效 | 401 | 20000 | `RELOGIN` |
| 权限不足 | 403 | 20001 | `CONTACT_ADMIN` |
| 系统参数键重复 | 409 | 31502 | `NONE` |
| 系统参数版本过期 | 409 | 31503 | `REFRESH` |
| Agent 执行资源不存在 | 404 | 30112 | `REFRESH` |
| Agent 已在执行 | 409 | 30114 | `NONE` |
| Agent 运行时离线 | 503 | 40112 | `RETRY_LATER` |

`ErrorStatusResolver` 优先匹配具体 `ReturnCode`，再按错误类别选择默认状态。适配器保留正确配对的自定义错误状态和响应头。控制器指定 4xx 或 5xx 却返回普通对象或成功结果时，MVC 保留错误状态，丢弃原正文，按状态生成安全的通用失败。例如，404 不得携带成功码 `10000`。未知技术异常默认返回 500 和 `40000`。

## 3. 失败值、异常与事务

沿用 [ADR 0035 的异常规则](0035-reuse-summer-exception-for-application-failures.md)和 [ADR 0051 的响应工厂](0051-merge-results-into-api-response.md)。写入前即可判定的拒绝可以直接返回 `ApiResponse.failure(...)`。写入后需要回滚时，让 `SummerException` 穿过事务边界，保留原始原因供内部排查。**直接返回失败值不会触发事务回滚。**

以版本过期为例，提交前发现旧版本和写入时触发乐观锁冲突都返回 HTTP 409、`31503` 和 `REFRESH`。后者还要验证业务写入、成功日志和待发送事件均已回滚。

显式公开文案优先，其次按请求语言和 `messageKey` 查找翻译，最后使用默认文案。字段校验错误通过 `violations` 按顺序返回字段路径和消息。响应中不得暴露原始异常、堆栈、内部类型或国际化参数。

## 4. 幂等与客户端恢复

| 条件 | 处理方式 |
| --- | --- |
| 必填幂等键缺失或空白 | HTTP 400，`11805`。可选键仍可省略 |
| 幂等键格式或长度不合法 | HTTP 400，`10003`，保留字段明细 |
| 同键、同一请求且已有成功回执 | 按原接口契约复用结果，避免重复写入 |
| 同键、不同请求 | HTTP 409，`30002`，先核对原请求 |
| 字典回执指纹相同，结果尚未生成 | HTTP 409，`30003`，等待或查询处理结果 |

系统参数复用现有版本快照保存请求指纹。历史快照没有指纹，只能核对操作者和操作类型，无法证明旧请求的全部输入一致。

Summer UI 保留每次失败请求的拒绝状态。401 进入登录恢复流程，403 延续授权刷新和权限探测规则。字段错误定位到可编辑字段。版本冲突时允许重新读取最新数据，保留用户改动，核对后由用户重新提交。未知动作按 `NONE` 处理。**任何恢复动作都不授权自动重放写请求或自动更换幂等键。**

## 5. 追踪、兼容与维护

- **追踪。** HTTP 请求日志和声明了操作日志的业务操作通过 `requestId` 关联。新增字段限于 `returnCode`、`messageKey` 和 `recoveryAction`，无对应信息时允许缺省。原始正文、字段值和异常内容不进入这些字段。详见[操作日志指南](../guides/operation-log.md)。
- **兼容。** 先更新读取端，再更新服务端。只有顶层 `code` 缺失时才识别旧结构。旧失败中的 `error.code = 10000` 映射到 `10003`。旧版 `success` 和顶层 `error` 的字段布局仅作历史参考。适配清单见[升级指南](../guides/exception-unification-migration.md)。
- **维护。** Java 枚举与默认状态解析器共同决定[返回码对照表](../guides/return-codes.md)、[JSON 目录](../guides/return-codes.json)和 [TypeScript 常量](../../summer-ui/src/utils/returnCodes.ts)。停用编号保留在目录中，禁止重新分配。原 Agent 通用码 `10101` 已停用。

## 取舍与验收

客户端需要同时处理 HTTP 状态和业务码，服务端需要维护稳定编号与翻译。这样可以区分同一 HTTP 状态下的不同处置方式，也允许调整文案而不改变客户端分支。新增编号、改变默认映射或停用旧码时，需要同步检查读取端、回归用例及迁移说明。

1. 校验普通成功、空成功、直接失败、异常失败、状态冲突和无正文响应。验证请求编号一致、无重复包装、无内部信息泄露。
2. 对同键重试、同键不同内容、写后回滚分别回读业务记录与事件。验证客户端保留草稿且只发送一次写请求。
3. 运行 `./gradlew :summer-manage-server:generateReturnCodes` 更新目录，再运行 `./gradlew :summer-manage-server:test --tests '*ExceptionArchitectureTest'` 核对同码语义、中文翻译、发布基线和生成文件。
