# ADR 0051　将 Results 类的响应构建能力合入 ApiResponse

> [ADR 0052](0052-use-top-level-response-code.md) 更新统一响应的 JSON 契约。顶层 `code` 为 `10000` 表示成功，通用参数错误为 `10003`，失败详情位于 `data.error`。 下文保留原始决策，旧字段布局和编号仅作历史记录。

2026-12-14 已接受。补充 [ADR 0008](0008-use-a-default-unified-response.md)，部分替代 [ADR 0035](0035-reuse-summer-exception-for-application-failures.md) 中所有应用错误响应都由全局异常处理器生成的要求。返回码遵循 [ADR 0009](0009-reserve-the-summer-error-namespace.md)。

## 合并对象

旧版 Summer MVC 的 `com.abluepoint.summer.mvc.domain.Results` 是静态工厂类。`Results.success(...)` 和 `Results.fail(...)` 创建 `Result<T>`，`Results.failView(...)` 为 MVC 异常解析器创建 JSON 视图。源码可在提交 `7b029f9c6` 的 `summer-mvc/src/main/java/com/abluepoint/summer/mvc/domain/Results.java` 查阅。提交 `336506bdf` 移除了该类。

## 决定

将旧版 `Results` 的成功和失败构建能力合入 Summer Common 的 `ApiResponse<T>`。调用方通过静态工厂直接返回响应，无需为预期的失败创建或抛出异常。统一响应只使用 `ApiResponse<T>`，不再引入独立的 `Results` 工具类或 `Result<T>` 包装层。

| 旧版入口 | 合并后的处理方式 |
| --- | --- |
| `Results.success()`、`Results.success(data)` | 分别使用 `ApiResponse.ok()` 和 `ApiResponse.success(data)`。保留 `success()` 实例方法作为布尔状态访问器 |
| `Results.success(msg, data)`、`Results.success(code, msg, data)` | 以 `success=true` 表示成功，保留业务数据。沿用现有 JSON 结构，不新增顶层成功码和消息字段 |
| `Results.fail(code, msg)`、`Results.fail(code, msg, data)` | 通过 `ApiResponse.failure(...)` 接受 `ReturnCode` 和可选消息。旧校验数据中的字段错误归入 `error.violations`，失败时 `data` 保持为空 |
| `Results.failView(...)` | MVC 负责将失败响应写成 JSON。Common 保持独立，视图类型 `ModelAndView` 留在 MVC 层 |

旧版 `CodeMessageEnum.OK` 的值为 `10000`，现行 `CommonReturnCode.INVALID_ARGUMENT` 也使用 `10000`。迁移时按业务含义选择返回码。客户端以 `success` 判断成功与否，只有失败时才读取 `error.code`。

| 结果 | `success` | `data` | `error` |
| --- | --- | --- | --- |
| 成功 | `true` | 业务值，允许无返回值 | `null` |
| 失败 | `false` | `null` | 必须提供返回码、消息和字段明细列表，列表可为空 |

普通 Controller 仍可返回业务对象，由 MVC 包装一次。返回已构建的 `ApiResponse` 时，MVC 保留其成功或失败状态。

## 何时返回，何时抛出

同一次系统参数更新可能在两个阶段发现版本冲突。

| 场景 | 处理方式 |
| --- | --- |
| 写入前发现提交版本已过期 | 直接返回 `ApiResponse.failure(SystemParameterReturnCode.VERSION_CONFLICT)`，跳过后续写入 |
| 写入时发生乐观锁异常，需要回滚 | 保留异常传播和原始 `cause`，由异常处理器转换为同一失败结果 |

两条路径都返回 HTTP 409 和数字 `31503`。是否抛出异常取决于调用链能否正常结束、是否需要回滚或重试。**返回失败值本身不触发事务回滚。** 已有写入需要撤销时，必须让异常穿过事务边界或显式标记回滚，避免部分提交。保留现有鉴权、幂等、审计和补偿行为。

需要中断调用链的自有异常继续使用 `SummerException`，字段校验可使用 `FieldValidationException`。保留框架和第三方异常的原生处理边界。未知技术故障由服务端记录，应用 JSON 端点安全兜底为 HTTP 500 和 `40000`。不得向客户端输出堆栈、原始异常或内部诊断信息。

## 静态工厂用法

业务代码可只传 `ReturnCode`，也可提供显式消息或有序的字段明细。带国际化参数时使用 `ApiResponse.failureWithArguments(code, args...)`。

```java
if (submittedVersion != currentVersion) {
    return ApiResponse.failure(SystemParameterReturnCode.VERSION_CONFLICT);
}
if (invalidValue) {
    return ApiResponse.failure(
            SystemParameterReturnCode.INVALID,
            "系统参数校验失败",
            List.of(new ApiError.FieldViolation("value", "请输入整数")));
}
return ApiResponse.success(view);
```

业务代码无需拼装 `ApiError`、传入 HTTP 状态或读取请求上下文。直接返回与异常转换共用静态工厂和校验逻辑。失败结果在适配完成前保留原始 `ReturnCode`、消息参数及字段明细，避免从数字反查枚举或丢失特定业务的状态映射。

普通应用 JSON 端点可直接返回 `ApiResponse<T>`。保留 `ResponseEntity<ApiResponse<T>>` 签名的端点可以注入 [ApiResponseResolver](../../summer-mvc/src/main/java/com/abluepoint/summer/mvc/support/ApiResponseResolver.java) 调用 `resolve(response)`。现有 `failure(ApiError, requestId)` 继续用于已完成状态和消息解析的适配层，保留显式设置的 HTTP 状态和响应头。

## HTTP 响应约定

- **返回码与状态**　`error.code` 始终是五位 JSON 整数。1 万段表示请求与参数错误，2 万段表示认证与权限错误，3 万段表示资源与业务状态错误，4 万段表示系统与依赖故障。MVC 使用 `ErrorStatusResolver` 优先匹配具体 `ReturnCode`，再按 `ErrorCategory` 映射。相同万位可以对应不同状态，例如 `30102` 对应 HTTP 412，`31503` 对应 HTTP 409。直接返回失败也必须设置相应的非 2xx 状态。
- **消息与明细**　显式消息非 `null` 时按原文输出，包括空串和空白。未指定消息时，按请求语言使用 `messageKey()` 和参数解析文案，找不到时使用 `defaultMessage()`。`error.violations` 保留字段路径、顺序和消息。
- **响应结构**　保留 `success`、`data`、`error`、`requestId`、`timestamp`。MVC 在写出时补齐请求标识和时间戳，确保 `requestId` 与 `X-Request-Id` 一致。内部的类型信息和消息参数不增加 JSON 字段。已有 `ApiResponse` 直接写出，禁止二次包装。
- **职责边界**　Common 保持与 Servlet 和 HTTP 无关。MVC 负责请求关联、语言和状态映射。Security 的认证及授权失败复用统一错误结构。OAuth2/OIDC、Actuator、文件、字节流、Range 和 `@RawResponse` 继续保留原有响应方式。已提交的响应不得重写。

## 验收

- 让同一失败分别从直接返回和异常处理到达 HTTP 边界，比较实际状态、数字返回码、消息、字段明细和响应头。分别验证请求标识关联和时间戳。
- 覆盖无数据成功、带数据成功、直接构建失败、显式消息与国际化回退、特殊状态映射和未知异常脱敏。验证响应只包装一次，且 `10000` 只用于无效参数错误。
- 在写入前拒绝和写入后回滚两种情况下回读数据，确认没有残留变更，失败不会触发成功通知或成功审计。
