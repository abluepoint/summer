# Summer 插件开发与安装 SOP

本流程用 [Spring 问候](examples/hello-spring/README.md) 从源码构建一个带页面、两个接口的租户插件。已有主包可从[上传预览](#5-上传预览并安装)开始。需要数据库、已发布配置、记录范围或审计时使用[资产台账](examples/plugin-data/README.md)。宿主侧的安装配置与 API 见[接入指南](summer-plugin.md)。

## 1. 验证开发环境

使用 JDK 21 和仓库根目录的 Gradle Wrapper。进入 Summer 仓库执行以下命令。

```sh
./gradlew :summer-manage-server:bootJar
./gradlew -p docs/guides/examples/hello-spring verifyPlugin
```

自检从主 JAR 读取清单、校验摘要和操作，在 Felix 中创建独立 Spring 上下文，调用 GET 和 POST 操作、读取页面并卸载。日志含 `PASS  hello-spring 1.0.0`。上传文件为 `docs/guides/examples/hello-spring/build/libs/hello-spring-1.0.0.jar`。此过程只覆盖打包和本机运行时，授权需经管理服务验证。

## 2. 设置插件身份

复制[示例工程](examples/hello-spring/)的 `settings.gradle.kts`、`build.gradle.kts` 和 `src`。先确定身份与作用域，再添加业务组件。

| 位置 | 示例 | 调整要求 |
| --- | --- | --- |
| [工程名](examples/hello-spring/settings.gradle.kts)与[声明](examples/hello-spring/src/main/summer-plugin.json)的 `pluginId` | `hello-spring` | 以小写英文字母开头，3–120 位，小写英文字母、数字及短横线 |
| [构建脚本](examples/hello-spring/build.gradle.kts) | `example.hello.spring`、`1.0.0` | 主包符号名和精确版本，已使用的同版本不能更换字节 |
| `domain` | `TENANT` | 目标租户及成员按当前授权执行。平台插件使用 `PLATFORM`，不要把两域的权限混用 |
| `spiRange` 与 `uiSdkRange` | `[1,2)` | 与目标宿主提供的版本匹配 |
| `summer.ui.menu@1` | `greeting` | 菜单 ID 为 `plugins/hello-spring/greeting`，页面只声明允许调用的操作 ID |

`Bundle-Vendor` 是包内的供应商声明。开发者与运维人员通过可信交付渠道核对来源和文件摘要。插件装配后可以执行 Java，页面脚本与管理台同源，安装权限应仅授予可信维护人员。

## 3. 编写 Spring MVC 接口

完整实现见 [GreetingController](examples/hello-spring/src/main/java/example/springgreeting/GreetingController.java)、[GreetingService](examples/hello-spring/src/main/java/example/springgreeting/GreetingService.java) 和 [GreetingRepository](examples/hello-spring/src/main/java/example/springgreeting/GreetingRepository.java)。示例保留方法参数名，操作 ID 为 `greet` 和 `translate`。

```java
@RestController
@RequestMapping("/greetings")
public class GreetingController {
    private final GreetingService greetings;

    public GreetingController(GreetingService greetings) {
        this.greetings = greetings;
    }

    public record Input(String name) {}
    public record Greeting(String message, String requestId) {}

    @GetMapping("/hello")
    @Field(param = "name", style = "pluginName")
    public Greeting greet(@RequestParam String name) {
        return greetings.create("zh", name);
    }

    @PostMapping(path = "/{language}", consumes = "application/json")
    @Field(param = "language", style = "pluginRecordId")
    @Field(param = "name", style = "pluginName")
    public Greeting translate(@PathVariable String language, @RequestBody Input input) {
        return greetings.create(language, input.name());
    }
}
```

1. 启用 `-parameters`，按请求来源声明路径、查询和 JSON 正文的全部字段。使用 Summer `@Field` 与具名 Style。可选查询字段同时设置 `@RequestParam(required = false)`、`@Field(required = false, ...)` 并选用可空类型。跨字段关系、权限、业务状态和并发版本在业务层检查。
2. 每项操作映射一条相对路径和一个 HTTP 方法。需要稳定操作 ID 时显式指定映射注解的 `name`。返回普通 DTO、列表、Map 或标量，由宿主包装响应。同步 JSON 接口的限制见[字段与组件约定](examples/hello-spring/README.md#3-声明与兼容范围)。
3. 在本插件内注入 `@Service` 和 `@Repository`。事务方法由其他 Bean 调用，避免自调用绕过代理。按需注入 `RequestIdAccessor`、受控 JDBC 或 [PublishedConfiguration](summer-plugin.md#已发布配置)。容器没有宿主父上下文。初始化阶段不写业务数据，销毁逻辑放入 `@PreDestroy`。
4. 从旧实现迁移时，删除激活器、服务注册和 `Bundle-Activator`，把原操作迁移到控制器。保留有意义的操作 ID，让构建脚本生成 HTTP 声明。不要手写第二套操作映射或在插件内打入宿主框架类。停用旧插件，备份并核对数据结构与授权，再按独立安装流程交付。处理器身份变化后需要核对新接口资源。

## 4. 随包交付页面和数据声明

- [页面模块](examples/hello-spring/src/main/resources/ui/greeting.mjs)导出 `createPage`，通过宿主传入的 React、组件和 `api.call` 调用 `greet` 和 `translate`。页面不持有令牌，不拼接租户或修订头。将依赖打进单个 ES 模块，把[样式](examples/hello-spring/src/main/resources/ui/greeting.css)限制在插件根节点。
- `generatePlugin` 扫描编译后的控制器生成 `backend`、`components` 和 `summer.http.endpoint@1`。打包后用 `jar tf` 核对 `META-INF/MANIFEST.MF`、`META-INF/summer-plugin.json`、组件类、页面模块和样式。修改代码后同步修改[自检用例](examples/hello-spring/src/probe/java/example/check/VerifyPlugin.java)，重新运行 `verifyPlugin`。
- 需要业务表时，声明 `summer.data.resource@1` 或 `@2` 的表、字段、主键及读写操作。在独立的「插件管理 → 数据源管理」菜单选择宿主数据源 Bean 和隔离方式。表前缀和 schema 由平台绑定决定。默认只验证结构，明确允许初始化时可创建缺失结构。插件只写逻辑表 SQL，不能请求任意宿主表。
- 需要字典或系统参数时，按实际操作声明 `summer.configuration.read@1`，分别配置业务接口与原配置资源资格。范围版台账还需关联记录范围权限，写入按[回执约定](summer-plugin.md#业务表与写入)使用幂等键。

### 明细和附件示例

运行 `./gradlew -p docs/guides/examples/plugin-data verifyPlugin -Pvariant=extended`。在 `build/extended/libs` 下找到 2.1.0 主包。按[分步说明](examples/plugin-data/README.md#明细与附件版-210)核对 11 个接口，区分列表、明细及五项附件操作。先为每个接口绑定必要的数据范围，再对文件用途显式配置文件库、临时保留分钟数和已关联保留天数。验证下载权限时使用同一登录令牌，撤权后重新发起下载。验收只使用合成文件。

## 5. 上传预览并安装

1. 确认管理服务已经[启用运行时](summer-plugin.md#3-配置管理服务)，当前平台账号同时有上传和登记权限。从「设置 → 平台与系统 → 插件管理 → 插件列表」进入，选择「安装插件」。
2. 上传一个主 JAR，最大 64 MiB。核对回显的名称、ID、版本、授权域、供应商、菜单、接口、配置读取和逻辑表，在「兼容范围与文件摘要」比对两项摘要。预览只读文件，不启动 Java，也不授予权限。
3. 如果包声明了数据表但尚未绑定，先在预览中完成配置，或去「数据源管理」配置后重新上传。测试连接与保存绑定不会创建表。已安装相同 ID 时禁止覆盖。
4. 当前账号确认安装。预览最长保留 15 分钟，过期或服务重启后重新上传。安装会装配、自检和释放插件，成功显示「已安装，待启用」。业务页面和接口在显式启用并获授权后才可用。直接接 API 时使用预览返回的版本与摘要，见[管理 API](summer-plugin.md#管理-api)。

## 6. 配置访问控制并启用

进入「设置 → 访问控制 → 权限管理」，创建「授权访问」权限，选择「保存并配置资源」。在「菜单资源」和「接口资源」中分别保存关联，接口来源为 `OSGI`。下面按三项独立授权演示，方便逐项撤销。

| 用途 | 资源 | Bearer 令牌所需范围 |
| --- | --- | --- |
| 打开页面 | `plugins/hello-spring/greeting` | `enterprise.plugins.read` |
| 中文问候 | `GET /api/v1/enterprises/{enterpriseId}/plugins/hello-spring/greetings/hello` | `enterprise.plugins.read` |
| 英文问候 | `POST /api/v1/enterprises/{enterpriseId}/plugins/hello-spring/greetings/{language}` | `enterprise.plugins.write` |

将权限授予目标租户的角色，核对当前账号的活动成员关系和角色。平台的插件维护权限不会自动授予租户业务权限。默认 Web 客户端只申请租户插件读范围，写操作还需客户端获准并实际取得对应委托。不要批量扩大其他客户端范围。

回到「插件列表」点击「启用」，打开「详情与诊断」核对 `ACTIVE`、安装标识、修订和操作路径。进入目标租户的「Spring 问候」，输入 `Summer`，点击「中文问候」应返回「你好，Summer！」。在写入资格齐备时点击「英文问候」应返回 `Hello, Summer!`。

## 7. 验收和排错

| 操作 | 预期 |
| --- | --- |
| 只给菜单或只给查询接口 | 前者能打开页面但请求被拒，后者能调用已授权接口但不能获取页面 |
| 缺少写范围或撤销写权限 | POST 被拒，GET 维持其原授权 |
| 传入多余字段、空名称或错误来源 | 返回字段校验错误，控制器不执行 |
| 改用其他租户、旧安装标识或旧修订 | 过期或无权请求被拒，不跨租户访问 |
| 停用、重新启用 | 停用后新调用失效。重启用后按新修订使用原有有效授权 |
| 管理服务重启 | 对已启用的安装重新校验文件和快照。损坏或缺失时保持不可调用 |
| 重复上传、跨账号确认 | 显示已安装版本并阻止覆盖。其他账号不能使用本次预览 |
| 卸载并重新安装 | 先停用并等待清理，移出菜单下的外部子项，确认审计投递完成。业务表、制品和操作记录保留，重装获得新安装标识 |

遇到拒绝时记录请求编号、插件 ID、安装标识、修订、请求方法和授权域。在「操作记录」核对已提交的变更。实例不兼容时检查包内控制器、组件清单、摘要和实际结构。勿在排错文件中记录令牌、凭据或业务请求正文。
