# Summer OSGi 插件接入

新插件请从[Spring MVC 示例](./examples/hello-spring/README.md)开始。已有原生 OSGi 服务可参阅[插件开发 SOP](./summer-plugin-development-sop.md)和[原始 SPI 示例](./examples/hello-summer/)。本文用于查阅宿主接入、审核清单和管理接口。

当前交付覆盖[设计方案](../specs/osgi-plugin-design.md)的单节点运行时、平台生命周期、动态菜单、随包 UI 及 HTTP 操作授权。管理服务可登记受信任版本、验证 Java 服务和同包页面、显式启停、切换版本、回退并按管理库恢复。插件与宿主共用 JVM，仅可运行平台已审查的代码。

**可用边界**　`ENABLED` 后仍要分别授权菜单与接口。授予菜单允许加载页面，授予接口允许执行对应操作。Spring 插件可通过[受控数据源](./examples/plugin-data/README.md)访问自己的业务表。数据资源第二版支持受控增列、归属回填、本人及部门范围、写入回执和业务审计。缓存、附件和多节点发布仍未接入。访问宿主数据的 `PluginAccess.read` 仍未开放。只支持 `OSGI` 来源。宿主不再发现 Spring 内置插件，旧“客户洞察”示例的静态路由与专用接口已移除。

## 1. 验证当前构建

在仓库根目录执行以下命令。第二条通过实际管理服务 Boot JAR 的 `PropertiesLauncher` 运行探针，只额外加载测试类。它会构建示例插件，经过安装、服务调用、页面读取、卸载再清理临时运行目录，无需启动第二个管理服务。

```bash
./gradlew verifyModuleBoundaries :summer-plugin:test :summer-plugin-spring:test :summer-plugin-autoconfigure:test
./gradlew :summer-manage-server:pluginBootCheck
./gradlew :summer-manage-server:test --tests '*OsgiPlugin*' --tests '*SpringPluginHttpTest' --tests '*PluginDataHttpTest' --tests '*PluginLifecycleHttpTest' --tests '*PluginConfigurationHttpTest' --tests '*PluginSchemaHttpTest' --tests '*PluginScopedHttpTest'
```

检查成功后，`summer-manage-server/build/plugin-example/` 中会留下已验证的示例 JAR 和 `registration.json`。前者的文件名给出下方配置所需的 JAR 摘要，后者给出管理接口使用的发布清单摘要。示例没有自动加入任何环境的审核清单。

[测试插件](../../summer-manage-server/src/test/java/com/abluepoint/summer/verification/PluginBootCheck.java)展示了完整的 JAR 内容与摘要计算。[运行时测试](../../summer-plugin/src/test/java/com/abluepoint/summer/plugin/PluginRuntimeTest.java)使用 bnd 构建两个依赖同一共享库的插件，并验证卸载顺序。

## 2. 准备受信任制品

管理服务已显式引入 `summer-plugin-starter`，聚合 Starter 不包含它。可选以下两种开发方式。

**Spring MVC 控制器。** 参考[工程](./examples/hello-spring/README.md)中的 `@RestController`、`@Service`、`@Repository` 和 `@Transactional`。运行 `./gradlew -p docs/guides/examples/hello-spring verifyPlugin`。构建根据注解生成 `backend=spring-mvc`、组件清单、HTTP 接口和包导入表，插件作者只维护身份、兼容范围和 UI 声明。使用带 Spring 适配器的宿主，装配前对照实际 Spring 映射重新校验清单。每个插件在独立的应用上下文内完成注入与事务代理，停用时等待调用退出并销毁组件。新包沿用 `OSGI` 来源、审核和角色授权。不要在 Spring 主包中额外注册激活器。

**原始 PluginEndpoint 服务。** 插件编译时用 `compileOnly` 引用 `summer-plugin` 的 [SPI](../../summer-plugin/src/main/java/com/abluepoint/summer/plugin/spi) 和 OSGi API。可用 bnd 制作标准 Bundle，或按[最小示例](./examples/hello-summer/build.gradle.kts)显式生成清单。禁止把这些契约的类再打入业务包。

- 主 Bundle 的 `Bundle-Version` 与发布版本一致。按设计第 4 节编写 `META-INF/summer-plugin.json`。每个操作注册一个 `PluginEndpoint`，服务属性 `summer.endpoint.id` 等于声明的操作 ID。实现 `verify()` 检查依赖，不能在自检时写业务数据。
- 主 Bundle 对 `com.abluepoint.summer.plugin.spi` 的导入范围与声明的 `spiRange` 一致，当前 SPI 与 UI SDK 校验基线为 `1.0.0`。页面使用单文件 `.mjs` 和可选的 `.css`，放在包内 `ui/` 目录。

两种开发方式共用以下制品规则。

- 平台预置制品时按真实文件内容的 SHA-256 十六进制小写摘要命名为 `<64位摘要>.jar`，放在只读制品目录。主包也可以由平台管理员在安装时上传，文件名不限，仍须匹配审核清单。工作目录另行分配，只有服务账号可写。所有 JAR 均需审核，禁止覆盖既有内容或使用符号链接。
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

## 4. 在平台管理插件

从「设置 → 平台与系统 → 插件管理」展开目录，选择「插件列表」进入 `/plugins`，选择「数据源管理」进入 `/plugin-data-sources`。管理员在「访问控制 → 菜单管理」中可调整这个设置菜单。平台目录安装步骤 67 会将原「管理工作台」下的默认「受信任插件」移到「平台与系统」，沿用 `plugins` 菜单标识。它不会启用管理工作台或已停用的插件菜单。插件自带的业务页面仍按各自的声明和布局发布。

首次安装时分别初始化下列权限。后续重启不会补回已撤销的授权。其他角色可在「平台管理 → 平台角色管理」中按需分配。旧版已有的自定义接口绑定继续按原权限生效。

| 权限 | 默认关联 |
| --- | --- |
| 查看插件和操作记录 `plugins-view` | 打开管理页、查看已安装插件与审核清单、查看诊断及操作记录 |
| 安装、启停和切换插件版本 `plugins-maintain` | 上传预览、登记、启用、停用、升级、回退 |
| 卸载插件 `plugins-uninstall` | 卸载已停止的插件 |
| 查看插件数据源 `plugins-sources-view` | 数据源管理菜单、当前绑定和可用数据源列表 |
| 维护插件数据源 `plugins-sources-maintain` | 测试连接、保存与解除绑定 |

平台目录安装步骤 68 将上传接口一次性关联到仍绑定插件登记接口的有效「授权访问」权限。该步骤不新增角色授权。若已单独配置上传接口，则保留原绑定。打开安装弹窗需要同时有上传和登记资格。

1. 选择「安装插件」，点击或拖入一个 OSGi 主包（`.jar`，最大 64 MB）。核对回显的名称、插件 ID、版本、授权域、主 Bundle、菜单和接口。在「兼容范围与文件摘要」核对 JAR 摘要和发布清单摘要。未匹配审核清单的有效包只能预览。确认后点「安装」，登记成功后状态为「已安装，待启用」。若该 ID 已安装，使用列表中的「切换版本」。
2. 配置插件的菜单与接口授权，点击「启用」。管理插件的权限不会授予插件业务访问权。
3. 升级或回退前先点「停用」。在「切换版本」里选择目标版本，按钮会按 OSGi 版本顺序显示「升级」或「回退」。完成后核对新版本并手动启用。回退不恢复历史业务数据。
4. 停用保留登记和授权。若页面显示「等待清理」，先重试清理。卸载前将挂在插件菜单下的其他页面移出。确认卸载后，插件移出已安装列表，当前菜单撤下，接口退役。保留历史版本、操作记录和业务数据。重装使用新的安装标识，修订号继续递增。重新核对菜单授权并为新接口资源配置权限。
5. 「操作记录」列出已提交的操作，可用完整插件 ID 查询。展开「版本详情」可核对当时的版本属性和请求编号。失败请求不计入成功操作记录。

### 数据源管理

平台菜单安装步骤 69 将原「插件管理」调整为目录，保留 `plugins` 的路径和原有授权。数据源菜单与读写接口单独授权。升级时，如果平台权限管理员角色仍有原插件查看或登记权限，则分别分配新的查看或维护权限。其他角色在「平台角色管理」中按需配置。

1. 在「数据源管理」点击「新增绑定」，选择或输入插件 ID。可在安装前配置。上传包预览为「未配置数据源」时，也可以点击「配置数据源」，保存后继续核对原包。
2. 从宿主已注册的数据源中选择「运行数据源」，选择「应用表前缀」并填写前缀，或选择「独立 Schema」并填写名称。默认仅核验现有表。首次需要创建缺失结构时，勾选「装配时创建缺失的表或 Schema」，按需选择独立的建表数据源。
3. 点击「测试连接」确认所选连接可用，再保存。测试与保存不执行建表。保存即时生效，装配已审核插件时才会创建或核验结构。切换存储位置前先迁移并核对数据，已启用或等待清理的插件不能修改或解除绑定。
4. 解除绑定只移除当前关联。业务表和变更记录保留。升级前曾用配置文件绑定的插件，需在本页面按原来的插件 ID、数据源与隔离位置重新建立绑定。制品审核清单继续独立管理。

绑定存于 [V1_0_43](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_43__plugin_data_sources.sql) 创建的 `summer_plugin_data_source`。以每个插件的最新修订判断有效性，已解除的历史修订不回退生效。数据源接口仅返回已注册的 Bean 名，不返回连接 URL 和凭据。

### 上传与审核

平台从上传内容的 `META-INF/MANIFEST.MF` 读取 Bundle 身份和版本，从 `META-INF/summer-plugin.json` 读取插件声明，校验引用的页面资源和操作。包中供应商由开发者填写，发布者取自平台审核记录。只有插件 ID、主 Bundle 符号名、版本和真实 JAR 摘要都匹配时，平台才返回发布清单摘要。预览不会装载 Java 服务、执行页面模块、登记菜单或改变授权。取消后无需卸载。

主包已在只读 `store` 中时优先使用该文件。若未预置，服务端将匹配审核清单的主包按摘要保存在 `work-directory/uploads/`，重复上传不覆盖。取消安装仍保留已审核的文件，未匹配审核清单的临时文件在解析结束后删除。请持久化该目录或预置主包，以便重启恢复。私有支持包和共享依赖仍须预先放到 `store`。登记、启用或切换时，运行时重新检查整组制品及服务，审核清单变更须重新加载服务。

### 详情与诊断

「OSGi 属性」列出主 Bundle 的符号名和版本、根 Feature、私有及共享依赖、SPI 和 UI SDK 兼容范围。插件装载后还显示 Felix 当前节点的 Bundle ID、实际状态以及制品提供的名称、供应商和说明。Bundle ID 只在对应节点本次装载期间有效。已停用的插件及历史版本仍可查看发布清单属性。

「安装信息」列出插件状态、审核状态、修订号、版本登记人、首次登记与最近变更时间、安装标识和发布清单摘要。首次登记时间按插件 ID 保留，重装会更换安装标识。「菜单与接口」列出可用于授权核对的路径和请求方法。

### 管理 API

用 [PluginRelease.artifactDigest()](../../summer-plugin/src/main/java/com/abluepoint/summer/plugin/api/PluginRelease.java) 计算**整份发布清单摘要**。本例无额外依赖，等价的命令如下。变量 `JAR` 指向已审核的主包。含多个制品时使用 Java API，支持包按清单顺序排列，共享库按标识排序。

```bash
digest=$(shasum -a 256 "$JAR" | awk '{print $1}')
printf 'summer-release-v1 test summer-plugin-echo-demo 1.0.0\nmain example.echo 1.0.0 %s\n' "$digest" |
  shasum -a 256 | awk '{print "sha256:" $1}'
```

只有上传预览接口接收主包。确认安装沿用 JSON 登记接口，使用预览返回的精确版本和发布清单摘要。登记接口仍支持已预置的审核版本，不能提交来源、路径、仓库地址、XML 或 JAR。关闭 OSGi 时仍能查询已有登记、诊断和操作记录，允许停用与卸载。上传、安装、启用和切换版本需要运行时就绪。预览不需要幂等键和修订号。每次生命周期变更提供 `Idempotency-Key` 和带双引号的 `If-Match`，首次登记和重装用 `"0"`，后续使用列表中的当前修订号。同一账号重试同一请求时复用原幂等键与原修订号。

| 操作 | 管理接口 | 结果 |
| --- | --- | --- |
| 列表 | `GET /api/v1/platform/plugins` | `items` 中只含当前登记，`catalog` 给出运行时状态、审核版本、待清理及未就绪插件。租户列表不返回审核清单 |
| 数据源列表 | `GET /api/v1/platform/plugins/data-sources` | 当前有效绑定、运行数据源选项、被锁定的插件 ID |
| 测试连接 | `POST /api/v1/platform/plugins/data-sources:check` | 校验命名空间与连接可用性，不建表。请求字段与保存相同 |
| 保存绑定 | `PUT /api/v1/platform/plugins/data-sources` | `pluginId`、`sourceBean`、`mode`、`tablePrefix` 或 `schema`、`initialize` 及可选的 `migrationBean`。携带幂等键及绑定的修订号，新增用 `"0"` |
| 解除绑定 | `DELETE /api/v1/platform/plugins/data-sources?pluginId=…` | 携带幂等键和当前绑定修订号，保留业务数据 |
| 结构预检 | `POST /api/v1/platform/plugins/{pluginId}:preflight` | 单独授权 `plugins.preflight`。带插件修订 `If-Match` 和 `version`、`artifactDigest`。返回完全限定的表名、需要的变更、受影响行数、绑定修订和可执行时的 `planDigest` |
| 重试业务审计 | `POST /api/v1/platform/plugins/{pluginId}:retry-audit` | 单独授权 `plugins.retryAudit`。带当前插件修订 `If-Match`。每次最多投递 100 个已提交事件，按事件 ID 去重 |
| 上传预览 | `POST /api/v1/platform/plugins/package` | `multipart/form-data`，仅一个文件字段 `file`。返回包信息、菜单、接口、`sha256`。审核匹配时返回 `publisher` 和 `artifactDigest`。已安装时还返回 `installedVersion` |
| 登记 | `POST /api/v1/platform/plugins` | 请求字段为 `pluginId`、`version`、`artifactDigest`。自检后释放临时装配，状态为 `REGISTERED` |
| 启用 | `POST /api/v1/platform/plugins/{pluginId}:enable` | 重验制品、服务和页面摘要，成功后进入 `ENABLED` |
| 诊断 | `GET /api/v1/platform/plugins/{pluginId}/diagnostic` | 检查目录信任、节点服务和待清理状态 |
| 停用 | `POST /api/v1/platform/plugins/{pluginId}:disable` | 先提交 `DISABLED`，再排空、卸载根 Feature。若超时，检查诊断并用新修订号重试停用 |
| 升级与回退 | `POST /api/v1/platform/plugins/{pluginId}:upgrade` | 先停用，提交目标 `version` 和 `artifactDigest`。升级到数据资源第二版还需 `planDigest`。目标版本也须在受信任清单中，切换后显式启用 |
| 卸载 | `POST /api/v1/platform/plugins/{pluginId}:uninstall` | 先停用并完成清理。返回 `UNINSTALLED` 和新修订号 |
| 操作记录 | `GET /api/v1/platform/plugins/operations` | 可选 `pluginId`、`page`、`size`，从第 0 页开始，默认 20 条，最多 100 条 |

升级已有管理库时，[V1_0_42](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_42__plugin_uninstall_and_history.sql) 扩展状态约束并给操作记录增加索引。出现 `UNINSTALLED` 记录后，旧服务不认识该状态，切回旧服务前须评估管理库兼容性。

## 5. 从租户菜单访问插件

1. 登记完成后，平台把页面加入菜单清单，按请求方法、完整路径、匹配条件和处理器身份登记来源为 `OSGI` 的接口资源。在「设置 → 访问控制 → 权限管理」新建「授权访问」权限，点击「保存并配置资源」。在「菜单资源」勾选 `plugins/echo-demo/demo` 并保存菜单关联，在「接口资源」搜索 `/plugins/echo-demo/echo`，将 `GET /api/v1/enterprises/{enterpriseId}/plugins/echo-demo/echo` 移到已选接口，确认保存。页面和查询可共用一个权限，维护操作可另建权限。若需独立撤销页面或查询访问，也可分成两项。
2. 在目标租户的角色管理中选择上述平台权限。登记阶段会把菜单合入平台清单，管理员原有布局和启停设置继续有效。插件停用时保留资源身份，导航隐藏页面，旧资源地址和操作请求立即失效。
3. 启用后打开「插件联调」，点击「调用插件接口」。页面模块与样式从主 Bundle 读取，导航只给出安装标识、修订、摘要和已声明的操作。浏览器在同源安全上下文中校验资源摘要，使用 Blob URL 加载。部署的 CSP 须允许相应脚本和样式，宿主不会主动放宽 CSP。
4. 若页面可见但调用返回 403，分别核对活动租户、角色的接口授权、OAuth 委托范围和当前修订。只有接口权限时仍可按相同契约直接调用，但不能获取页面资源。停用或撤权时页面外壳通过会话事件补读导航。切换租户或断线重连也会重新校验。

租户清单接口 `GET /api/v1/enterprises/{enterpriseId}/plugins` 需要独立的接口授权。它只列出当前节点已就绪、租户当前主体拥有可用 Web 页面的 OSGi 插件。接口调用权限仍按操作独立判定。

### 页面契约

主包页面导出 `createPage({React, ui})`，返回接收 `api` 的 React 组件。[宿主](../../summer-ui/src/menu/PluginPageHost.tsx)当前提供 `Button`、`Card`、`Input`、`Space`、`Table`、`Typography`。用 `api.call("echo")` 调用声明中列出的操作，第二个参数可包含 `path`、`query`、`body`。路径使用相对模板，不能提供外部 URL。样式选择器按 `[data-plugin="echo-demo"]` 限定范围。插件作者仍需审查 JS 依赖与 CSS 作用域，摘要校验无法隔离同页代码。

| 请求 | 宿主校验 |
| --- | --- |
| `GET /api/v1/enterprises/{enterpriseId}/plugin-ui/{pluginId}/{installId}/{revision}/{pageId}/{asset}` | 仅接受 `module` 或已声明的 `style`。按当前导航重新检查实际页面资格，不能凭目录资格下载。返回原始字节，禁用缓存 |
| `/api/v1/enterprises/{enterpriseId}/plugins/{pluginId}/{相对路径}` | 方法与模板、当前角色、活动租户、字段契约、安装标识和生效修订分别校验。宿主补齐 `X-Tenant-Id`、`X-Plugin-Install-Id` 和 `X-Plugin-Revision`，处理器只接收已验证的参数 |
| 平台域同类请求 | 前缀改为 `/api/v1/platform`，独立检查平台身份和授权，租户授权不能代替平台权限 |

动态 HTTP 操作支持声明 GET、POST、PUT、PATCH、DELETE。带请求体时声明 `consumes: application/json`。字段使用 `pluginPage`、`pluginSize`、`pluginRecordId`、`pluginName`、`pluginOption`、`pluginVersion` 或 `requestTextStyle`，复用 Summer MVC 的来源冲突、未知字段和类型检查。Bearer 的 GET 和页面读取范围为 `enterprise.plugins.read` 或 `platform.plugins.read`，其他方法要求同域的 `plugins.write` 范围。宿主不自动扩大 OAuth 客户端的委托范围。

可在 `summer-ui` 目录执行 `node --test scripts/verify-plugin-pages.mjs`。该测试使用本机 Chrome 和模拟资源，覆盖模块、样式摘要不符，租户上下文变化后的迟到响应，以及正常加载、调用和清理。

## 6. 插件可用的平台能力

| 扩展点 | 插件提供 | 宿主提供 |
| --- | --- | --- |
| `summer.ui.menu@1` | 菜单声明、页面模块及可选样式，页面声明可调用的操作 ID | 将页面加入菜单清单，按当前权限加载资源，提供 React、UI 组件和 `api.call` |
| `summer.http.endpoint@1` | Spring 控制器生成的映射及字段，或实现 `PluginEndpoint` 的 OSGi 服务 | 生成独立接口资源，检查身份、授权域、角色、委托范围和修订，按 Style 验证字段，包装响应 |
| `summer.data.resource@1` | Spring 主包声明逻辑表、字段、主键和读写操作 ID | 注入 `DataSource`、`JdbcTemplate`、`NamedParameterJdbcTemplate`、`JdbcClient`，按应用隔离存储，按租户绑定记录 |
| `summer.data.resource@2` | 在原有表声明上增加可空列、可选的回填值和可选的 `scope` 映射 | 结构预检、受控回填、范围约束及范围表业务写入的幂等回执与审计 |
| `summer.configuration.read@1` | 每个操作允许读取的字典和参数键 | 以本次调用者身份读取生效选项和经审查的整数，不提供草稿或令牌 |

例如[问候页面](./examples/hello-summer/src/main/resources/ui/greeting.mjs)调用 `api.call('greet', { query: { name: 'Summer' } })`。宿主按[包内声明](./examples/hello-summer/src/main/resources/META-INF/summer-plugin.json)补齐租户路径和请求头，校验后交给[问候服务](./examples/hello-summer/src/main/java/example/greeting/GreetingEndpoint.java)。服务通过 `request.fields().get("name")` 取得输入，返回 `PluginResult`。页面列出的操作仍需服务端授权。

Spring 插件可通过构造器或 `@Autowired` 注入本插件组件及 `RequestIdAccessor`。控制器使用标准映射注解，宿主调用前按 Summer 的 `@Field` 校验并绑定参数。返回 DTO、列表或标量，由宿主统一包装。宿主只接入同步 JSON 操作，不提供任意 Servlet 对象或宿主 Bean 查找。具体限制见[开发说明](./examples/hello-spring/README.md#3-声明与兼容范围)。

**数据存储。** 管理服务使用 `spring.datasource.url` 指向的 MySQL 库，`summer_plugin` 保存当前状态，`summer_plugin_release` 保存版本清单和快照，`summer_plugin_operation` 保存操作回执。JAR 文件保存在节点制品目录。应用业务表按[数据源管理](#数据源管理)保存的绑定选择。使用 `TABLE_PREFIX` 映射到同一库内的前缀表，使用 `SCHEMA` 映射到独立 schema。未绑定时可预览声明，不能启用数据访问。默认只核验结构，显式勾选初始化选项后才可创建缺失的表或 schema。卸载保留业务数据。读写操作集合变化会变更对应接口的资源指纹，须复核权限。详见[数据源配置与示例](./examples/plugin-data/README.md)及[ADR 0067](../adr/0067-plugin-data-source-isolation.md)。

### 已发布配置

在包的 `extensions` 下按操作列出读取要求。以下片段对应[配置版资产台账](./examples/plugin-data/src/configured/summer-plugin.json)。预览与诊断显示申请的键和操作，不读取值。

```json
"summer.configuration.read@1": [
  { "id": "settings", "dictionaries": ["asset-category"], "parameters": ["asset.name.max-length"] },
  { "id": "create", "dictionaries": ["asset-category"], "parameters": ["asset.name.max-length"] },
  { "id": "rename", "parameters": ["asset.name.max-length"] }
]
```

Spring 通过构造器注入 `com.abluepoint.summer.plugin.spi.PublishedConfiguration`。调用 `dictionary("asset-category")` 获取当前允许的选项，以 `integer("asset.name.max-length")` 获取名称长度上限。原始 SPI 从本次 `access.configuration()` 读取。不要保存该引用、传入调用者、切换线程或用前端选项代替服务端校验。

| 核对项 | 最小条件 |
| --- | --- |
| 业务调用 | 已审核、已启用。当前角色拥有对应操作，令牌 GET 有 `enterprise.plugins.read`，其他方法有 `enterprise.plugins.write`。页面另需菜单授权 |
| 分类 | 当前主体具有 `platform.dictionary.read`、原 `GET /public/dictionaries/{code}` 资格及字典读取数据范围。只返回生效、已启用且对当前主体可见的公开项 |
| 长度 | 当前主体具有 `system.parameter.read` 或原资源认可的委托范围、原 `GET /api/v1/platform/system-parameters/{key}` 资格及参数读取数据范围。首批仅允许宿主明确声明的 `asset.name.max-length`，类型 `INTEGER`，范围 1–120 |
| 失效 | 角色、成员、接口或范围失效时拒绝。切换租户重新发起调用。选项或参数发生变化后刷新页面，写入时仍重新验证 |

平台参数和字典版本属于平台。切换租户后校验成员和操作资格，两个均有资格的租户可能看到同一生效值。不要为解决拒绝而分配平台管理员或扩大所有客户端的写范围。变更某个操作的读取键后复核该操作的新接口资源。默认 `summer-ui` 没有额外申请插件写权限。

### 业务表升级与写入

1. 在「插件管理 → 插件列表」停用已有插件，等待清理结束。管理员在「数据源管理」核对当前绑定和初始化选项。确认业务数据备份可用。
2. 在「切换版本」选择已审核的目标版本。核对物理表名、列类型、回填行数和待核验归属数量。预检与审计重投接口都要求 `platform.plugins.write` 及各自的接口权限，不自动加入已有角色。新资源权限可在「访问控制 → 权限管理」按需配置。
3. 升级到数据资源第二版时，向 `:upgrade` 提交预检返回的 `planDigest`，连同 `version`、`artifactDigest`、原修订和本次幂等键。未完成归属映射、预检过期或绑定已变时先重新预检。中途失败时不要启用，核对已提交的 DDL 和剩余空值。回退代码不会删除新列。
4. 复核变更后的 OSGI 接口身份和关联数据权限，再显式启用。在「详情与诊断」查看已提交回执与待投递审计数。投递中断后可用「重试投递」，此操作不会重做业务写入。

上传预览和「详情与诊断」会显示范围表声明的负责人列和部门列。范围表的每次写入须使用一个 `Idempotency-Key`，限 1–128 个英文字母、数字、点、冒号、下划线或短横线。页面宿主为声明了幂等写入的操作生成键，本次挂载期间在网络中断或服务异常后手动重试相同提交会复用原键。宿主不主动重放写入。直连客户端自行保存键，重试须保留请求体、操作及当前安装修订。改换请求内容会发生冲突，撤权后不能用旧键取回回执。写入结果序列化后上限 60 KiB。独立库的投递故障可恢复，不能保证业务库与平台审计同时可见。

详见[范围版资产台账](./examples/plugin-data/README.md#范围版资产台账)及[升级与审计决策](../adr/0070-upgrade-and-authorize-plugin-data.md)。

### 宿主注册扩展点

宿主实现 [ExtensionPoint](../../summer-plugin/src/main/java/com/abluepoint/summer/plugin/api/ExtensionPoint.java) 并登记 Spring Bean，或通过 `PluginRuntime.open` 的附加参数显式传入。用 `new Key("example.metrics", 1)` 标识主版本，清单写为 `example.metrics@1`，每个条目必须带唯一的 `id`。宿主适配器只在受信任的宿主代码中实现。上传未审核包也会执行校验，因此 `validate` 只能解析和检查声明。`prepare` 在处理器就绪后取得快照，返回可关闭句柄。停用和失败按准备顺序的逆序关闭。新增适配器若对外提供行为，还应接入对应服务的发布、授权及撤销流程。

[注册决策](../adr/0069-version-plugin-extension-points-and-configuration-reads.md)和[本机验收](../acceptance/plugin-extensions/README.md)分别说明契约及实测范围。
