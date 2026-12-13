# 异常统一迁移与兼容说明

异常统一的原始基线见[规格](../specs/summer-exception-unification-spec.md)和 [ADR 0035](../adr/0035-reuse-summer-exception-for-application-failures.md)。下文使用当前 Java API 名称。

## 迁移到五位整数返回码

Java 接口 `ErrorCode` 改为 `ReturnCode`，包名仍为 `com.abluepoint.summer.common.error`。将 `CommonErrorCode`、`MvcErrorCode` 和业务枚举的 `*ErrorCode` 后缀改为 `*ReturnCode`，将 `SummerException.errorCode()` 改为 `SummerException.returnCode()`。自定义的 `MessageResolver` 和 `ErrorStatusResolver` 实现也需更新参数类型。

`ReturnCode.code()` 和 `ApiError.code()` 的返回类型为 `int`。自定义实现按错误类型指定五位整数，已有国际化文案通过 `messageKey()` 继续使用旧键。请同步更新依赖并重新编译所有 Java 调用方，旧字节码无法直接链接。

**HTTP 客户端需要同步升级。** 失败响应的 `error.code` 从字符串变为 JSON 数字。例如原先判断 `error.code === 'SUMMER_FORBIDDEN'` 的代码应改用 `error.code === 20001`。HTTP 403、消息、字段明细和请求标识的含义保持不变。如果已接入早期的数字版本，请同步更新判断条件。例如幂等键冲突改为 `30002`，`10001` 现表示请求体超限。完整映射见[返回码对照表](return-codes.md)。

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
- `ApiError` 保留三参数构造器，新增的 `source` 组件只在进程内携带类型化返回码和消息解析信息。Jackson 的 JSON 仍只包含 `code`、`message` 和 `violations`。使用 Java 记录模式解构或反射读取记录组件的代码需要适配。该内部信息不能通过 JSON 往返恢复。

- [构造器调用示例](../../scripts/acceptance/LegacySummerExceptionClient.java)和[工厂调用示例](../../scripts/acceptance/UnifiedExceptionClient.java)均使用当前 JAR 编译，验证迁移后的调用语义。历史 M0 字节码验收仅适用于当时的版本。
- 旧 `FieldValidationException$Violation` 二进制类已删除。引用该类的既有字节码会发生 `NoClassDefFoundError`，必须迁移并重新编译。
- `new FieldValidationException.Violation(...)` 形式的部分旧源码可因静态嵌套类型继承而重新编译，实际绑定到 `SummerException.Violation`。这不恢复旧二进制类，也不构成保留兼容别名。
- 显式 `import ...FieldValidationException.Violation` 要求旧 canonical 名称，重新编译会失败；应改为 `import ...SummerException.Violation`。不能笼统声称所有旧字段校验源码均失败或全部兼容。
- 已退出生产的领域异常类不提供临时兼容子类。外部源码、字节码或反射配置若引用这些类，须同步迁移；发布前按仓库版本政策处理公开 API 变化，不把 SNAPSHOT 构建当作兼容补丁版本发布。

## 升级与回退

升级时使用同一冻结构建的完整模块组合，核对每份 JAR 及可执行包内库的 SHA-256；不得混用新 Common 和旧调用模块。数据库结构、既有数据与接口路由保持不变。客户端和后端应同时切换返回码类型。

回退使用完整、已验证的源码或制品检查点。当前已归档的 M2 检查点是基础层通过后的整套版本，**不是实施前的 M0 完整运行版本**。其 29 份 JAR 和可执行包应整体使用；回退演练另核健康、核心错误响应与精确自有测试资源清理。单个 API 客户端通过、JAR 存在或静态检查不等于回退验收。

本说明不授权推送、发布、部署或关闭父需求 Issue。最终工程验收记录另外说明实际运行范围、跳过/门控、独立审阅和剩余风险，不替代组织 CMMI 评估或人类签字。
