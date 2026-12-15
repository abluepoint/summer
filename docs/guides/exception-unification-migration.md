# 异常统一迁移与兼容说明

异常统一的原始基线见[规格](../specs/summer-exception-unification-spec.md)和 [ADR 0035](../adr/0035-reuse-summer-exception-for-application-failures.md)。下文使用当前 Java API 名称。

## 迁移到五位整数返回码

Java 接口 `ErrorCode` 改为 `ReturnCode`，包名仍为 `com.abluepoint.summer.common.error`。将 `CommonErrorCode`、`MvcErrorCode` 和业务枚举的 `*ErrorCode` 后缀改为 `*ReturnCode`，将 `SummerException.errorCode()` 改为 `SummerException.returnCode()`。自定义的 `MessageResolver` 和 `ErrorStatusResolver` 实现也需更新参数类型。

`ReturnCode.code()` 和 `ApiError.code()` 的返回类型为 `int`。自定义实现按错误类型指定五位整数，已有国际化文案通过 `messageKey()` 继续使用旧键。请同步更新依赖并重新编译所有 Java 调用方，旧字节码无法直接链接。

## 从 1.1.24 升级 HTTP 客户端

[ADR 0052](../adr/0052-use-top-level-response-code.md) 将业务结果统一到顶层 `code`。服务端只写新结构。优先更新读取端，随后更新服务端和对等服务。客户端只在缺少顶层 `code` 时兼容旧版，避免把嵌套的 `10000` 误当成功。历史字符串消息键应按[返回码对照表](return-codes.md)迁移。

| 旧客户端 | 新客户端 |
| --- | --- |
| `body.success === true` | `body.code === 10000` |
| 成功数据 `body.data` | 保持原值，空成功为 `null` |
| `body.error.code === 10000` | `body.code === 10003`，通用参数错误 |
| 其余 `body.error.code` | `body.code`，原数字不变 |
| `body.error.message`、`body.error.violations` | `body.data.error.message`、`body.data.error.violations` |
| 无恢复建议 | `body.data.error.recoveryAction`，未知动作按 `NONE` 处理 |

前端使用 [readEnvelope 与 readFailure](../../summer-ui/src/utils/apiResponse.mjs) 解析。HTTP 401、403 仍由统一拦截器处理登录恢复和授权刷新。保留失败请求的拒绝状态，禁止因恢复动作自动重放写操作。`requestId`、`timestamp`、HTTP 状态和响应头的语义保持不变。

## 应用调用

[ADR 0051](../adr/0051-merge-results-into-api-response.md) 将旧版 `Results` 的构建能力合入 [ApiResponse](../../summer-common/src/main/java/com/abluepoint/summer/common/response/ApiResponse.java)。普通 MVC 接口可以直接返回以下结果。示例中每行代表一个独立分支。

```java
return ApiResponse.ok();
return ApiResponse.success(view);
return ApiResponse.failure(SystemParameterReturnCode.VERSION_CONFLICT);
return ApiResponse.failure(CommonReturnCode.NOT_FOUND, "系统参数不存在");
return ApiResponse.failureWithArguments(CommonReturnCode.NOT_FOUND, key);
return ApiResponse.failure(SystemParameterReturnCode.INVALID, "系统参数校验失败",
        List.of(new ApiError.FieldViolation("value", "请输入整数")));
```

无数据成功使用 `ok()`，实例方法 `response.success()` 继续返回布尔值。MVC 为直接返回的结果关联请求标识。关闭 `summer.mvc.wrap-responses` 只关闭普通业务值的自动包装，显式返回的类型化失败仍会解析状态和文案。

保留 `ResponseEntity` 签名的端点可注入 `ApiResponseResolver`，用 `responses.resolve(ApiResponse.failure(code))` 生成完整的 HTTP 响应。若成功数据需要转换成其他 DTO，先用 `if (!result.success()) return responses.resolveFailure(result);` 传递失败，再处理成功数据。标注 `@RawResponse` 的端点需自行选择该适配器或显式设置状态、响应头和请求标识。

**直接返回失败值不会触发事务回滚。** 写入前能判定的拒绝可以直接返回。写入后需要回滚、重试或保留原始故障时，继续抛出异常，并让事务边界处理。

```java
throw SummerException.withMessage(returnCode, "保留的业务消息", cause);
```

显式消息非 null 时按字面输出，包括空串、空白和占位符字符；null 沿用现有消息解析器、语言和默认文本。消息参数数组和 violations 列表保存结构快照，不承诺对其中任意对象进行深复制。cause 用于内部追踪，不进入错误信封。

只有实际携带固定字段明细的校验失败使用公共 `FieldValidationException`，它继承 `SummerException` 并复用同一份信息。类型名称含 Validation 不构成保留资格。字段明细采用公共类型：

```java
new FieldValidationException(List.of(
        new SummerException.Violation("name", "不能为空")));
```

不为状态、资源、权限、幂等或重试新增异常子类；不增加任意 data/details/context 属性。HTTP 状态由 MVC 的 typed `ErrorStatusResolver` 适配，异常本身不保存 HTTP 字段。JDK、Spring 和第三方异常仍按原生边界处理。仅对既有应用边界已经公开的原生业务拒绝，保留必要的窄转换及原 cause；未知技术错误使用安全兜底文字。

## Java 兼容边界

- `success(data, requestId)` 与 `failure(apiError, requestId)` 保留。后者面向已确定 HTTP 状态的适配层，必须提供非空的 `ApiError`。如果直接返回仅含数字码的旧式失败且没有设置错误状态，MVC 以 HTTP 500 兜底。新代码应优先传入类型化的 `ReturnCode`。
- `ApiError` 保留三参数构造器。`source` 只在进程内携带类型化返回码和消息解析信息。`ApiResponse.code()` 返回编号，JSON 的 `data.error` 只包含 `message`、`recoveryAction` 和 `violations`。使用 Java 记录模式解构或反射读取记录组件的代码需要适配。该内部信息不能通过 JSON 往返恢复。

- [构造器调用示例](../../scripts/acceptance/LegacySummerExceptionClient.java)和[工厂调用示例](../../scripts/acceptance/UnifiedExceptionClient.java)均使用当前 JAR 编译，验证迁移后的调用语义。历史 M0 字节码验收仅适用于当时的版本。
- 旧 `FieldValidationException$Violation` 二进制类已删除。引用该类的既有字节码会发生 `NoClassDefFoundError`，必须迁移并重新编译。
- `new FieldValidationException.Violation(...)` 形式的部分旧源码可因静态嵌套类型继承而重新编译，实际绑定到 `SummerException.Violation`。这不恢复旧二进制类，也不构成保留兼容别名。
- 显式 `import ...FieldValidationException.Violation` 要求旧 canonical 名称，重新编译会失败；应改为 `import ...SummerException.Violation`。不能笼统声称所有旧字段校验源码均失败或全部兼容。
- 已退出生产的领域异常类不提供临时兼容子类。外部源码、字节码或反射配置若引用这些类，须同步迁移；发布前按仓库版本政策处理公开 API 变化，不把 SNAPSHOT 构建当作兼容补丁版本发布。

## 升级与回退

升级时使用同一冻结构建的完整模块组合，核对每份 JAR 及可执行包内库的 SHA-256；不得混用新 Common 和旧调用模块。数据库结构、既有数据与接口路由保持不变。客户端和后端应同时切换返回码类型。

回退使用完整、已验证的源码或制品检查点。当前已归档的 M2 检查点是基础层通过后的整套版本，**不是实施前的 M0 完整运行版本**。其 29 份 JAR 和可执行包应整体使用；回退演练另核健康、核心错误响应与精确自有测试资源清理。单个 API 客户端通过、JAR 存在或静态检查不等于回退验收。

本说明不授权推送、发布、部署或关闭父需求 Issue。最终工程验收记录另外说明实际运行范围、跳过/门控、独立审阅和剩余风险，不替代组织 CMMI 评估或人类签字。

## 从 1.1.26 迁移错误处理逻辑

保持现有四个顶层字段。先让调用方兼容下表中的新旧失败，再升级服务端。HTTP 客户端应始终读取实际状态，不从万位推断状态。Agent WebSocket、运行时上报、文件流和 OAuth 协议沿用原有格式。登出端点 `DELETE /api/v1/session` 保留无正文约定，成功为 204，会话存储故障为 503。

| 场景 | 先前的判断 | 升级后的判断 |
| --- | --- | --- |
| Agent 参数、权限、附件 | 10101 | 参数 10003、拒绝 20001、内容过大 10001 |
| Agent 资源、状态、并发 | 10101 | 资源不存在 30112、状态冲突 30113、执行中 30114、限流 30004 |
| Agent 依赖及连接 | 10101 | 依赖不可用 40109、运行时离线 40112、上游响应异常 40001。已识别的运行时离线改为 HTTP 503 |
| 成员和组织资源不存在 | HTTP 404 伴随 10803 | HTTP 404 和 30000。目录输入被拒绝仍保留 10803 |
| 幂等键缺失或空白 | 部分接口使用业务参数码或 409 | 必填键缺失使用 HTTP 400 和 11805，格式或长度不合法使用 400 和 10003。可选键仍允许省略 |
| 同键提交不同请求 | 部分接口使用普通冲突码 | HTTP 409 和 30002。存在相同指纹且仍未生成结果的字典回执使用 409 和 30003 |
| 邮箱及模板版本冲突 | 32803、32804、32903 | 返回码保留，动作改为 REFRESH |
| 项目文件运行时不可用 | 43106 | 返回码保留，动作改为 RETRY_LATER，先核对文件是否已经写入 |

系统参数版本记录在原有 snapshot_json 中保存请求指纹，区分操作、操作者、版本和参数内容。旧快照缺少指纹时仍检查操作者和操作类型，无法核对历史请求的完整输入。升级无需新增表或列。客户端处理幂等冲突时应先查原操作结果，禁止自动更换幂等键再次写入。

Java 的 `ApiError` 新增仅供日志使用的 `messageKey` 记录组件，沿用原有构造器，响应 JSON 不包含这个组件。依赖记录解构或反射枚举全部组件的 Java 调用方需适配。旧的公开幂等冲突枚举项标记为弃用，跨模块判断应使用公共编号。

使用 `apiRequest` 处理普通业务请求。显式传入的错误适配器可以保留页面特有的错误类型。认证、取消与独立协议按各自接口处理。参数错误按 violations 中的字段定位，版本变更读取最新内容后，由用户核对再保存。
