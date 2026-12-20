# Summer OSGi 插件接入

当前交付覆盖[设计方案](../specs/osgi-plugin-design.md)的单节点运行时、平台生命周期、动态菜单、随包 UI 及 HTTP 操作授权。管理服务可登记受信任版本、验证 Java 服务和同包页面、显式启停、切换版本、回退并按管理库恢复。插件与宿主共用 JVM，仅可运行平台已审查的代码。

**可用边界**　`ENABLED` 后仍要分别授权菜单与接口。授予菜单允许加载页面，授予接口允许执行对应操作。插件私有库迁移、记录范围、缓存和多节点发布尚未接入，本阶段的动态分派器拒绝 `PluginAccess.read`，不向插件提供通用数据库连接。只支持 `OSGI` 来源。宿主不再发现 Spring 内置插件，旧“客户洞察”示例的静态路由与专用接口已移除。

## 1. 验证当前构建

在仓库根目录执行以下命令。第二条通过实际管理服务 Boot JAR 的 `PropertiesLauncher` 运行探针，只额外加载测试类。它会构建示例插件，经过安装、服务调用、页面读取、卸载再清理临时运行目录，无需启动第二个管理服务。

```bash
./gradlew verifyModuleBoundaries :summer-plugin:test :summer-plugin-autoconfigure:test
./gradlew :summer-manage-server:pluginBootCheck
./gradlew :summer-manage-server:test --tests '*OsgiPlugin*' --tests '*PluginLifecycleHttpTest'
```

检查成功后，`summer-manage-server/build/plugin-example/` 中会留下已验证的示例 JAR 和 `registration.json`。前者的文件名给出下方配置所需的 JAR 摘要，后者给出管理接口使用的发布清单摘要。示例没有自动加入任何环境的审核清单。

[测试插件](../../summer-manage-server/src/test/java/com/abluepoint/summer/verification/PluginBootCheck.java)展示了完整的 JAR 内容与摘要计算。[运行时测试](../../summer-plugin/src/test/java/com/abluepoint/summer/plugin/PluginRuntimeTest.java)使用 bnd 构建两个依赖同一共享库的插件，并验证卸载顺序。

## 2. 准备受信任制品

管理服务已显式引入 `summer-plugin-starter`，聚合 Starter 不包含它。插件编译时用 `compileOnly` 引用 `summer-plugin` 的 [SPI](../../summer-plugin/src/main/java/com/abluepoint/summer/plugin/spi) 和 OSGi API。用 bnd 制作标准 Bundle，禁止把这些契约的类再打入业务包。

- 主 Bundle 的 `Bundle-Version` 与发布版本一致。按设计第 4 节编写 `META-INF/summer-plugin.json`。每个操作注册一个 `PluginEndpoint`，服务属性 `summer.endpoint.id` 等于声明的操作 ID。实现 `verify()` 检查依赖，不能在自检时写业务数据。
- 主 Bundle 对 `com.abluepoint.summer.plugin.spi` 的导入范围与声明的 `spiRange` 一致，当前 SPI 与 UI SDK 校验基线为 `1.0.0`。页面使用单文件 `.mjs` 和可选的 `.css`，放在包内 `ui/` 目录。
- 每个制品按真实文件内容的 SHA-256 十六进制小写摘要命名为 `<64位摘要>.jar`，由平台放在只读制品目录。工作目录另行分配，只有服务账号可写。所有 JAR 均需审核，禁止覆盖既有内容或使用符号链接。
- 编写者可提供有序的 `support` 数组作为私有支持 Bundle，或用 `shared` 映射声明共享 Feature。每个共享 Feature 当前对应一个库 Bundle。同一节点上的引用必须锁定同一版本与摘要。

## 3. 配置管理服务

默认关闭。以下为受控部署配置示例，路径与占位摘要需替换为实际值。管理库使用 Flyway 增量脚本 [V1_0_35](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_35__osgi_plugin_releases.sql)。[V1_0_36](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_36__plugin_installation_identity.sql) 为 OSGi 插件分配稳定的安装标识。[V1_0_37](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_37__osgi_only_plugins.sql) 将历史非 OSGi 登记归档到 `summer_plugin_archive`，旧示例菜单退役，保留历史布局和授权。插件主表仅接收有安装标识的 OSGi 记录。只有第一阶段旧快照且未记录处理器身份的历史插件需停用后升级到新的审核版本，宿主不会为旧快照推断接口权限。升级已有库前先按项目流程备份。只在单节点环境启用此版本。

```yaml
summer:
  plugin:
    enabled: true
    store: /var/lib/summer/approved
    work-directory: /var/lib/summer/osgi
    timeout: 10s
    approved:
      - publisher: test
        plugin-id: echo-demo
        version: 1.0.0
        main:
          symbolic-name: example.echo
          version: 1.0.0
          sha256: "<主 Bundle 的 64 位摘要>"
```

应用启动时读取审核清单。同一 JVM 只允许一个运行时。每次启动均创建新的 Felix 和 Karaf 数据目录，正常关闭时清理本次目录。不要预设 `karaf.home`、`karaf.base`、`karaf.etc` 或 `karaf.data`。节点用本地仓库和精确版本装配。管理服务沿用 Tomcat 的 URL 工厂，仅允许重新打开当前 Features Core 的 XSD，避免争用 JVM 全局处理器。`timeout` 限制等待基础服务、排空和关闭的时间，无法强行中断同进程插件代码。

## 4. 通过受信任插件入口登记

用 [PluginRelease.artifactDigest()](../../summer-plugin/src/main/java/com/abluepoint/summer/plugin/api/PluginRelease.java) 计算**整份发布清单摘要**。本例无额外依赖，等价的命令如下。变量 `JAR` 指向已审核的主包。含多个制品时使用 Java API，支持包按清单顺序排列，共享库按标识排序。

```bash
digest=$(shasum -a 256 "$JAR" | awk '{print $1}')
printf 'summer-release-v1 test summer-plugin-echo-demo 1.0.0\nmain example.echo 1.0.0 %s\n' "$digest" |
  shasum -a 256 | awk '{print "sha256:" $1}'
```

在「受信任插件」填写 `echo-demo`、`1.0.0` 和上述带 `sha256:` 前缀的结果。只允许平台已有读写权限。管理 API 仅按审核清单识别 OSGi 发布版本，不接收来源、路径、仓库地址、XML 或 JAR。关闭 OSGi 时仍能查询已有登记与诊断，不能登记或启用新版本。直接调用 API 时，每次变更提供 `Idempotency-Key` 和带双引号的 `If-Match`，首次登记用 `"0"`，后续使用列表中的当前修订号。同一账号重试同一请求时复用原幂等键与原修订号。

| 操作 | 管理接口 | 结果 |
| --- | --- | --- |
| 登记 | `POST /api/v1/platform/plugins` | 请求字段为 `pluginId`、`version`、`artifactDigest`。自检后释放临时装配，状态为 `REGISTERED` |
| 启用 | `POST /api/v1/platform/plugins/{pluginId}:enable` | 重验制品、服务和页面摘要，成功后进入 `ENABLED` |
| 诊断 | `GET /api/v1/platform/plugins/{pluginId}/diagnostic` | 检查目录信任、节点服务和待清理状态 |
| 停用 | `POST /api/v1/platform/plugins/{pluginId}:disable` | 先提交 `DISABLED`，再排空、卸载根 Feature。若超时，检查诊断并用新修订号重试停用 |
| 升级与回退 | `POST /api/v1/platform/plugins/{pluginId}:upgrade` | 先停用，提交目标 `version` 和 `artifactDigest`。目标版本也须在受信任清单中，切换后显式启用 |

## 5. 从租户菜单访问插件

1. 在平台权限目录创建两项授权访问的业务权限。菜单权限关联 `plugins/echo-demo/demo`，调用权限关联 `GET /api/v1/enterprises/{enterpriseId}/plugins/echo-demo/echo`。接口来源为 `OSGI`。两项可以分别授予、撤回。
2. 在目标租户的角色管理中选择上述平台权限。登记阶段会把菜单合入平台清单，管理员原有布局和启停设置继续有效。插件停用时保留资源身份，导航隐藏页面，旧资源地址和操作请求立即失效。
3. 启用后打开「插件联调」，点击「调用插件接口」。页面模块与样式从主 Bundle 读取，导航只给出安装标识、修订、摘要和已声明的操作。浏览器在同源安全上下文中校验资源摘要，使用 Blob URL 加载。部署的 CSP 须允许相应脚本和样式，宿主不会主动放宽 CSP。
4. 若页面可见但调用返回 403，分别核对活动租户、角色的接口授权、OAuth 委托范围和当前修订。只有接口权限时仍可按相同契约直接调用，但不能获取页面资源。停用或撤权时页面外壳通过会话事件补读导航。切换租户或断线重连也会重新校验。

租户清单接口 `GET /api/v1/enterprises/{enterpriseId}/plugins` 需要独立的接口授权。它只列出当前节点已就绪、租户当前主体拥有可用 Web 页面的 OSGi 插件。接口调用权限仍按操作独立判定。

### 页面契约

主包页面导出 `createPage({React, ui})`，返回接收 `api` 的 React 组件。当前提供 `Button`、`Card`、`Input`、`Space`、`Spin`、`Table`、`Typography`。用 `api.call("echo")` 调用声明中列出的操作，第二个参数可包含 `path`、`query`、`body`。路径使用相对模板，不能提供外部 URL。样式选择器按 `[data-plugin="echo-demo"]` 限定范围。插件作者仍需审查 JS 依赖与 CSS 作用域，摘要校验无法隔离同页代码。

| 请求 | 宿主校验 |
| --- | --- |
| `GET /api/v1/enterprises/{enterpriseId}/plugin-ui/{pluginId}/{installId}/{revision}/{pageId}/{asset}` | 仅接受 `module` 或已声明的 `style`。按当前导航重新检查实际页面资格，不能凭目录资格下载。返回原始字节，禁用缓存 |
| `/api/v1/enterprises/{enterpriseId}/plugins/{pluginId}/{相对路径}` | 方法与模板、当前角色、活动租户、字段契约、安装标识和生效修订分别校验。宿主补齐 `X-Tenant-Id`、`X-Plugin-Install-Id` 和 `X-Plugin-Revision`，处理器只接收已验证的参数 |
| 平台域同类请求 | 前缀改为 `/api/v1/platform`，独立检查平台身份和授权，租户授权不能代替平台权限 |

动态 HTTP 操作支持声明 GET、POST、PUT、PATCH、DELETE。带请求体时声明 `consumes: application/json`。字段使用 `pluginPage`、`pluginSize`、`pluginRecordId`、`pluginName`、`pluginVersion` 或 `requestTextStyle`，复用 Summer MVC 的来源冲突、未知字段和类型检查。Bearer 的 GET 和页面读取范围为 `enterprise.plugins.read` 或 `platform.plugins.read`，其他方法要求同域的 `plugins.write` 范围。宿主不自动扩大 OAuth 客户端的委托范围。

可在 `summer-ui` 目录执行 `node --test scripts/verify-plugin-pages.mjs`。该测试使用本机 Chrome 和模拟资源，覆盖模块、样式摘要不符，租户上下文变化后的迟到响应，以及正常加载、调用和清理。
