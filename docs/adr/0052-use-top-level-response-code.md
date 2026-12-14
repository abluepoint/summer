# ADR 0052　统一响应使用顶层 code，成功码固定为 10000

2026-12-14 已接受。替代 [ADR 0009](0009-reserve-the-summer-error-namespace.md) 中 `10000` 的原有含义及 [ADR 0051](0051-merge-results-into-api-response.md) 的 JSON 字段布局。保留响应工厂、异常处理、事务边界和 [ADR 0008](0008-use-a-default-unified-response.md) 的适用范围。

## 决定

应用 JSON 响应只包含 `code`、`data`、`requestId`、`timestamp` 四个顶层字段。`code` 为五位 JSON 整数。客户端先按 HTTP 处理传输结果，再根据顶层 `code` 判断业务结果。成功数据中允许有名为 `error` 或 `code` 的业务字段。

| 结果 | HTTP | 顶层 code | data |
| --- | --- | --- | --- |
| 有数据成功 | 2xx | 10000 | 原始业务数据 |
| 无数据成功且有响应体 | 2xx | 10000 | null |
| 失败 | 4xx 或 5xx | 10001–49999 | 只包含 error 对象 |

HTTP 204、304 无需添加正文。已有独立协议和原始资源响应沿用其格式。手动输出 `ApiResponse` 的 `@RawResponse` 端点、认证授权处理器和会话过滤器使用同一 JSON 表示。`requestId` 与 `X-Request-Id` 对应，`timestamp` 使用响应创建时间。

`10000` 专用于成功，不能传入 `SummerException` 或作为 `ApiError` 的编号。通用参数错误 `SUMMER_INVALID_ARGUMENT` 迁至空闲的 `10003`，保留请求体超限 `10001` 和方法不允许 `10002`。其他编号、消息键和 HTTP 映射保持不变。完整示例和动作定义见[返回码对照表](../guides/return-codes.md)。

## Java 与客户端

- `ApiResponse.code()` 返回顶层编号。Java 的 `success()`、`data()` 和 `error()` 继续提供类型化访问。失败时 Java 的业务数据为 `null`，JSON 写出时将错误详情放入 `data.error`。Jackson 读取 `ApiResponse<T>` 时先判断编号，只有成功分支才将数据绑定到 `T`。
- 失败详情固定为 `message`、`recoveryAction`、`violations`。动作由 `ReturnCode.recoveryAction()` 决定，允许具体枚举覆盖。动作仅用于提示下一步，不能自动重放写入。服务端内部的消息参数、异常、堆栈和类型信息不得写入响应。
- 参数错误、登录失效和权限不足分别默认提示修正输入、登录和联系管理员。版本冲突可提示刷新，暂时不可用可提示稍后重试。无明确建议时使用 `NONE`。字段错误仍按原有顺序输出。
- 业务层可以直接返回失败，也可以抛出异常。两条路径应产生相同的 HTTP 状态、返回码、消息、恢复动作和字段明细。直接返回失败不会触发事务回滚。

## 升级与验收

这是对旧 JSON 客户端的破坏性变更。先部署兼容两种结构的读取端，再升级服务端。旧版的 `error.code = 10000` 表示参数错误。只有缺少顶层编号时才可识别旧格式，禁止把旧嵌套编号提升为成功。对等服务和外部客户端应在升级前核对版本。详见[迁移说明](../guides/exception-unification-migration.md)。

验收覆盖普通值、空成功、业务数据含 error、直接失败、抛出异常、认证失败、字段校验、特殊状态和 JSON 往返。验证失败只输出一次编号，旧顶层 `success` 和 `error` 字段均不存在。检查请求关联、事务回滚及无正文或独立协议边界。
