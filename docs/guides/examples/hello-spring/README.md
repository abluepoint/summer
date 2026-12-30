# 用 Spring MVC 开发 Summer 插件

这个例子把「Spring 问候」页面、两个租户接口和三个 Spring 组件放入同一个 OSGi 主包。开发者写控制器、服务和仓储，构建任务从注解生成 HTTP 声明。宿主用 Apache Felix 装载插件，并为它创建独立的 Spring 容器。

## 1. 构建和自检

准备 JDK 21 和包含 `summer-plugin-spring` 的管理服务。在 Summer 仓库根目录执行以下命令。

```sh
./gradlew :summer-manage-server:bootJar
./gradlew -p docs/guides/examples/hello-spring verifyPlugin
```

独立工程可使用 Summer 仓库中的 Gradle Wrapper，明确指定管理服务 JAR。在示例工程目录执行以下命令，按实际位置设置 `SUMMER_HOME`。

```sh
"$SUMMER_HOME/gradlew" -p . verifyPlugin \
  -PhostJar="$SUMMER_HOME/summer-manage-server/build/libs/summer-manage-server.jar"
```

看到 `PASS  hello-spring 1.0.0  ACTIVE -> 你好，Summer！ -> Hello, Summer! -> unloaded` 表示已用实际 Boot JAR 装载插件、调用两个方法、读取页面资源并卸载。自检用 SQLite 内存连接管理只读事务，不需要启动 HTTP 服务。访问控制仍需在管理服务验证。

## 2. 开发接口

- [GreetingController](src/main/java/example/springgreeting/GreetingController.java) 用 `@RestController`、`@RequestMapping`、`@GetMapping` 和 `@PostMapping` 声明接口。每个输入字段用 Summer 的 `@Field` 及具名 Style 指明约束。
- [GreetingService](src/main/java/example/springgreeting/GreetingService.java) 用构造器注入仓储和宿主的 `RequestIdAccessor`，方法使用 `@Transactional(readOnly = true)`。控制器也演示了字段注入。
- [GreetingRepository](src/main/java/example/springgreeting/GreetingRepository.java) 是普通 `@Repository` 组件，读取示例内置模板。当前插件没有自动配置 JPA 仓库、独立业务库、任意 SQL 或宿主管理库访问。
- [页面](src/main/resources/ui/greeting.mjs) 用 `api.call('greet', { query: { name } })` 和 `api.call('translate', { path: { language: 'en' }, body: { name } })` 访问接口。请求编号由宿主提供。

| 操作 ID | Spring 映射 | 请求示例 | 返回的 message |
| --- | --- | --- | --- |
| `greet` | `GET /greetings/hello` | `?name=Summer` | 你好，Summer！ |
| `translate` | `POST /greetings/{language}` | 路径变量 `en`，JSON 正文 `{"name":"Summer"}` | Hello, Summer! |

## 3. 声明与兼容范围

[源声明](src/main/summer-plugin.json)维护身份、授权域、兼容范围和菜单。Gradle 的 `generatePlugin` 读取编译后的类，在 `build/generated/summer-plugin.json` 生成 `backend`、`components` 和 `extensions["summer.http.endpoint@1"]`。生成的清单和包导入表写入 JAR。不要在源声明重复配置 HTTP 操作或添加 `Bundle-Activator`。将框架 JAR 作为编译依赖，避免在插件内复制 Spring、Summer 或 OSGi 类型。

- 每个操作使用一个公共实例方法、一条相对路径和一个 HTTP 方法。支持 GET、POST、PUT、PATCH、DELETE。以 Java 方法名为操作 ID，也可用 `@GetMapping(name = "list", path = "/list")` 等注解固定 ID。ID 在插件内唯一，页面的 `endpoints` 列表引用这些 ID。
- 路径和查询参数可用 `@PathVariable`、`@RequestParam` 或保留参数名的普通参数。构建已启用 `-parameters`。路径变量必须有对应的 `@Field`。可选查询字段同时声明 `@RequestParam(required = false)` 和 `@Field(required = false, ...)`，使用可空的 Java 类型。
- JSON 写操作接受一个 `@RequestBody` 对象。声明每个顶层字段，至少一个字段必填。正文、查询及路径按来源分别验证。也可以接收 `FieldValues` 读取已验证的字段。当前支持 `pluginPage`、`pluginSize`、`pluginRecordId`、`pluginName`、`pluginVersion`、`requestTextStyle`。
- 返回普通 DTO、记录、列表、Map 或标量，宿主统一包装响应。当前支持同步 JSON 操作，方法不能直接接收 Servlet 请求、Cookie、任意头、文件流或使用 `@FieldList`。自定义响应状态码和异步返回值不在本契约内。
- 事务使用宿主提供的事务管理器，在可代理的非 final 类及方法上声明。请从其他 Bean 调用事务方法。插件可以注入本插件的组件及受控服务，不能直接注入宿主的任意 Bean。当前平台未给 `PluginAccess.read` 分配业务数据访问能力。
- 在登记、启用、版本切换和恢复时可能创建新容器。初始化应避免写入业务数据或调用外部服务。释放工作放在 `@PreDestroy` 方法中。

## 4. 审核、安装与授权

1. 从 `build/review/1.0.0/<摘要>/` 获取审核文件。审核 Java、JS、依赖和两种摘要。管理员将 `approved-entry.properties` 合入目标环境的审核清单并重新加载服务。若索引 0、1 已占用，可用 `-PcatalogIndex=2` 生成下一条配置。保留既有条目。
2. 打开「设置 → 平台与系统 → 插件管理 → 插件列表 → 安装插件」，上传 `build/libs/hello-spring-1.0.0.jar`，核对菜单和两条接口。预览不执行 Java，未审核的包不能安装。确认安装后插件处于待启用状态。
3. 在「访问控制 → 权限管理」关联菜单 `plugins/hello-spring/greeting` 和来源为 `OSGI` 的接口。路径前缀为 `/api/v1/enterprises/{enterpriseId}/plugins/hello-spring`，后接上表中的映射。可把页面和 GET 绑定到一项权限，为 POST 单独建权限。
4. 将权限授予目标租户角色，启用插件并用该角色打开页面。Bearer 令牌还需 GET 对应的 `enterprise.plugins.read` 或 POST 对应的 `enterprise.plugins.write`。当前 Web 客户端默认只申请租户插件的读取范围。即使角色获授 POST 权限，仍需同步核对 OAuth 客户端登记和令牌实际范围。只授查询权限时，英文按钮应收到拒绝。
5. 修改已发布内容时用新版本构建，例如 `-PpluginVersion=1.1.0`。升级前先停用。处理器类、方法签名、路径、HTTP 方法或操作 ID 变化时要重新核对接口绑定。原有 SPI 插件可以继续使用原开发方式。
