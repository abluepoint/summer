# Summer OSGi 插件接入

从[开发 SOP](summer-plugin-development-sop.md)和[Spring MVC 示例](examples/hello-spring/README.md)开始。本文说明管理服务、安装、访问控制和平台能力。需要业务表的插件可直接查看[资产台账](examples/plugin-data/README.md)。

**当前约定**　管理员上传一个 OSGi 主 JAR，平台解析内容并回显，确认安装后单独启用。插件的 HTTP 接口统一由 Spring MVC 控制器提供。每个插件 ID 只保留一份当前安装。详见 [ADR 0071](../adr/0071-install-spring-mvc-plugins-from-upload.md)。

**可用边界**　`ENABLED` 后仍要分别授权菜单与接口。授予菜单允许加载页面，授予接口允许执行对应操作。Spring 插件可通过[受控数据源](./examples/plugin-data/README.md)访问自己的业务表。数据资源第二版支持本人及部门范围、写入回执和业务审计。[明细与附件版](./examples/plugin-data/README.md#明细与附件版-210)演示独立授权的记录投影与私有文件。多节点发布仍是后续工作。只支持 `OSGI` 来源。宿主不再发现 Spring 内置插件，旧“客户洞察”示例的静态路由与专用接口已移除。

## 1. 验证当前构建

在仓库根目录执行以下命令。第二条通过实际管理服务 Boot JAR 的 `PropertiesLauncher` 运行探针，只额外加载测试类。它会构建示例插件，经过安装、服务调用、页面读取、卸载再清理临时运行目录，无需启动第二个管理服务。

```bash
./gradlew verifyModuleBoundaries :summer-plugin:test :summer-plugin-spring:test :summer-plugin-autoconfigure:test
./gradlew :summer-manage-server:pluginBootCheck
./gradlew :summer-manage-server:test --tests '*plugin.*' --tests '*PluginManagedBoundaryHttpTest' --tests '*MenuNavigationHttpTest.*Plugin*'
```

验证通过后，`summer-manage-server/build/plugin-example/` 中有用于联调的 Spring MVC 示例 JAR 和 `registration.json`。确认安装使用上传预览返回的三个字段，不能直接凭一份 JSON 安装。

[测试插件](../../summer-manage-server/src/test/java/com/abluepoint/summer/verification/PluginBootCheck.java)展示了完整的 JAR 内容与摘要计算。[运行时测试](../../summer-plugin/src/test/java/com/abluepoint/summer/plugin/PluginRuntimeTest.java)使用 bnd 构建两个依赖同一共享库的插件，并验证卸载顺序。

## 2. 构建 Spring MVC 插件

管理服务已显式引入 `summer-plugin-starter`，聚合 Starter 不包含它。业务插件仍由 Felix 装载。Java 代码与宿主共享 JVM，前端脚本同源运行。拥有安装权限的人员可以让服务执行代码，只向可信的运维角色分配此权限，安装前核实 JAR 来源和内容。

**Spring MVC 控制器。** 参考[工程](./examples/hello-spring/README.md)中的 `@RestController`、`@Service`、`@Repository` 和 `@Transactional`。运行 `./gradlew -p docs/guides/examples/hello-spring verifyPlugin`。构建根据注解生成 `backend=spring-mvc`、组件清单、HTTP 接口和包导入表，插件作者只维护身份、兼容范围和 UI 声明。使用带 Spring 适配器的宿主，装配前对照实际 Spring 映射重新校验清单。每个插件在独立的应用上下文内完成注入与事务代理，停用时等待调用退出并销毁组件。新包沿用 `OSGI` 来源和角色授权。不要在 Spring 主包中额外注册激活器。

- 主包声明 `Bundle-SymbolicName` 和三段式 `Bundle-Version`，可使用 OSGi 限定符。使用 `Bundle-Vendor` 标记发布者。主包包含 `META-INF/summer-plugin.json` 与所引用的页面文件。传入的文件名不参与身份判定。
- HTTP 操作必须配套 `backend: "spring-mvc"` 和构建工具生成的组件清单，不能携带 `Bundle-Activator`。纯页面包可省略后端。旧服务插件需将操作迁移到同一主包内的控制器，明确声明字段来源、操作 ID 和路径。原包保留诊断和停用、卸载入口，不再发布旧处理器。
- 主 Bundle 的包导入范围与 `spiRange` 对齐，SPI 与 UI SDK 当前校验基线为 `1.0.0`。页面使用单文件 `.mjs` 和可选的 `.css`，放在包内 `ui/` 目录。

## 3. 配置管理服务

默认关闭。启用时指定可写、持久化的工作目录。管理库使用 Flyway 增量脚本 [V1_0_35](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_35__osgi_plugin_releases.sql)。[V1_0_36](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_36__plugin_installation_identity.sql) 为 OSGi 插件分配稳定的安装标识。[V1_0_37](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_37__osgi_only_plugins.sql) 将历史非 OSGi 登记归档到 `summer_plugin_archive`，旧示例菜单退役，保留历史布局和授权。插件主表仅接收有安装标识的 OSGi 记录。缺少处理器身份的历史快照不能用于发布接口，管理员需要先停用并迁移旧实现。升级已有库前先按项目流程备份。只在单节点环境启用此版本。

```yaml
summer:
  plugin:
    enabled: true
    work-directory: /var/lib/summer/plugins
    timeout: 10s
```

接入新插件不需要修改配置或重启。`store` 是可选的只读存量文件目录。同一 JVM 只允许一个运行时。每次启动均创建新的 Felix 和 Karaf 数据目录，正常关闭时清理本次目录。不要预设 `karaf.home`、`karaf.base`、`karaf.etc` 或 `karaf.data`。节点用本地仓库和精确版本装配。管理服务沿用 Tomcat 的 URL 工厂，仅允许重新打开当前 Features Core 的 XSD，避免争用 JVM 全局处理器。`timeout` 限制等待基础服务、排空和关闭的时间，无法强行中断同进程插件代码。

## 4. 在平台管理插件

从「设置 → 平台与系统 → 插件管理」展开目录，选择「插件列表」进入 `/plugins`，选择「数据源管理」进入 `/plugin-data-sources`。管理员在「访问控制 → 菜单管理」中可调整这个设置菜单。平台目录安装步骤 67 会将原「管理工作台」下的默认「受信任插件」移到「平台与系统」，沿用 `plugins` 菜单标识。它不会启用管理工作台或已停用的插件菜单。插件自带的业务页面仍按各自的声明和布局发布。

首次安装时分别初始化下列权限。后续重启不会补回已撤销的授权。其他角色可在「平台管理 → 平台角色管理」中按需分配。旧版已有的自定义接口绑定继续按原权限生效。

| 权限 | 默认关联 |
| --- | --- |
| 查看插件和操作记录 `plugins-view` | 打开管理页、查看已安装插件、诊断及操作记录 |
| 安装和启停插件 `plugins-maintain` | 上传预览、登记、启用和停用 |
| 卸载插件 `plugins-uninstall` | 卸载已停止的插件 |
| 查看插件数据源 `plugins-sources-view` | 数据源管理菜单、当前绑定和可用数据源列表 |
| 维护插件数据源 `plugins-sources-maintain` | 测试连接、保存与解除绑定 |

平台目录安装步骤 68 将上传接口一次性关联到仍绑定插件登记接口的有效「授权访问」权限。该步骤不新增角色授权。若已单独配置上传接口，则保留原绑定。打开安装弹窗需要同时有上传和登记资格。 目录步骤 70 退役已删除的接口，仅更新未编辑的维护权限名称，保留历史授权关联。

1. 在「插件列表」选择「安装插件」，点击或拖入一个 OSGi 主包（`.jar`，最大 64 MiB）。核对名称、插件 ID、版本、授权域、主 Bundle、菜单和接口。在「兼容范围与文件摘要」核对 JAR 摘要和发布摘要。涉及业务表时先完成绑定。点击「安装」会装配并自检，成功后显示「已安装，待启用」。
2. 配置插件的菜单与接口授权，点击「启用」。管理插件的权限不会授予插件业务访问权。
3. 已安装同一 ID 时只能查看新上传包的信息，不能覆盖安装。操作记录保留历史上的升级和回退，当前不提供在线切换版本。
4. 停用保留登记和授权。若页面显示「等待清理」，先重试清理。卸载前将挂在插件菜单下的其他页面移出。确认卸载后，插件移出已安装列表，当前菜单撤下，接口退役。保留历史版本、操作记录和业务数据。重装使用新的安装标识，修订号继续递增。重新核对菜单授权并为新接口资源配置权限。
5. 「操作记录」列出已提交的操作，可用完整插件 ID 查询。展开「版本详情」可核对当时的版本属性和请求编号。失败请求不计入成功操作记录。

### 数据源管理

平台菜单安装步骤 69 将原「插件管理」调整为目录，保留 `plugins` 的路径和原有授权。数据源菜单与读写接口单独授权。升级时，如果平台权限管理员角色仍有原插件查看或登记权限，则分别分配新的查看或维护权限。其他角色在「平台角色管理」中按需配置。

1. 在「数据源管理」点击「新增绑定」，选择或输入插件 ID。可在安装前配置。上传包预览为「未配置数据源」时，也可以点击「配置数据源」，保存后继续核对原包。
2. 从宿主已注册的数据源中选择「运行数据源」，选择「应用表前缀」并填写前缀，或选择「独立 Schema」并填写名称。默认仅核验现有表。首次需要创建缺失结构时，勾选「装配时创建缺失的表或 Schema」，按需选择独立的建表数据源。
3. 点击「测试连接」确认所选连接可用，再保存。测试与保存不执行建表。保存即时生效，装配插件时才会创建或核验结构。切换存储位置前先迁移并核对数据，已启用或等待清理的插件不能修改或解除绑定。
4. 解除绑定只移除当前关联。业务表和变更记录保留。升级前曾用配置文件绑定的插件，需在本页面按原来的插件 ID、数据源与隔离位置重新建立绑定。

绑定存于 [V1_0_43](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_43__plugin_data_sources.sql) 创建的 `summer_plugin_data_source`。以每个插件的最新修订判断有效性，已解除的历史修订不回退生效。数据源接口仅返回已注册的 Bean 名，不返回连接 URL 和凭据。

### 上传与预览

平台从 `META-INF/MANIFEST.MF` 读取 Bundle 身份和版本，从 `META-INF/summer-plugin.json` 读取插件声明并校验页面资源及操作。发布者取自 `Bundle-Vendor`，允许 1–120 位 ASCII 字母、数字、点、下划线和短横线，首位为字母或数字。缺少或不匹配时使用 `local`。平台同时回显原始供应商。发布者由包内声明，不能据此认证作者。

预览时不执行插件类，不发布菜单和接口。单节点最多保留 16 项预览，写入后 15 分钟过期。预览只属于上传账号。关闭弹窗不会安装，临时文件在过期、被替换、淘汰或服务正常关闭时释放。过期、服务重启或切换账号后请重新上传。

确认时核对插件 ID、版本、摘要及操作者。服务重新计算文件摘要，按内容将主包保留到 `work-directory/uploads/`。已有只读 `store` 中存在相同摘要名的文件时优先校验该文件。每次装配核验文件与声明。重启后平台从 `summer_plugin_release` 读取当前安装固定的发布信息和快照，只恢复启用中的兼容实例。文件缺失或校验失败时停止提供服务，管理员应核对诊断和持久化文件。

### 详情与诊断

「OSGi 属性」列出主 Bundle 的符号名和版本、根 Feature、私有及共享依赖、SPI 和 UI SDK 兼容范围。插件装载后还显示 Felix 当前节点的 Bundle ID、实际状态以及制品提供的名称、供应商和说明。Bundle ID 只在对应节点本次装载期间有效。已停用的插件及历史版本仍可查看发布清单属性。

「安装信息」列出插件状态、修订号、版本登记人、首次登记与最近变更时间、安装标识和发布清单摘要。首次登记时间按插件 ID 保留，重装会更换安装标识。「菜单与接口」列出可用于授权核对的路径和请求方法。

### 管理 API

管理台和 API 客户端使用上传响应的 `artifactDigest` 确认安装。它由 [PluginRelease](../../summer-plugin/src/main/java/com/abluepoint/summer/plugin/api/PluginRelease.java) 按规范化发布内容计算。`sha256` 是文件本身的摘要。下面用 `hello-spring` 自检二者。

```bash
JAR=docs/guides/examples/hello-spring/build/libs/hello-spring-1.0.0.jar
digest=$(shasum -a 256 "$JAR" | awk '{print $1}')
printf 'summer-release-v1 example summer-plugin-hello-spring 1.0.0\nmain example.hello.spring 1.0.0 %s\n' "$digest" |
  shasum -a 256 | awk '{print "sha256:" $1}'
```

只有上传预览接口接收主包。确认安装沿用 JSON 登记接口，使用预览返回的精确版本和发布清单摘要。登记接口必须命中当前账号的有效预览，不能提交来源、路径、仓库地址、XML 或 JAR。关闭 OSGi 时仍能查询已有登记、诊断和操作记录，允许停用与卸载。上传、安装、启用需要运行时就绪。预览不需要幂等键和修订号。每次生命周期变更提供 `Idempotency-Key` 和带双引号的 `If-Match`，首次登记和重装用 `"0"`，后续使用列表中的当前修订号。同一账号重试同一请求时复用原幂等键与原修订号。

| 操作 | 管理接口 | 结果 |
| --- | --- | --- |
| 列表 | `GET /api/v1/platform/plugins` | `items` 中只含当前登记，`catalog` 给出运行时、大小限制、待清理与未就绪插件、当前制品信息。租户接口不返回管理目录 |
| 数据源列表 | `GET /api/v1/platform/plugins/data-sources` | 当前有效绑定、运行数据源选项、被锁定的插件 ID |
| 测试连接 | `POST /api/v1/platform/plugins/data-sources:check` | 校验命名空间与连接可用性，不建表。请求字段与保存相同 |
| 保存绑定 | `PUT /api/v1/platform/plugins/data-sources` | `pluginId`、`sourceBean`、`mode`、`tablePrefix` 或 `schema`、`initialize` 及可选的 `migrationBean`。携带幂等键及绑定的修订号，新增用 `"0"` |
| 解除绑定 | `DELETE /api/v1/platform/plugins/data-sources?pluginId=…` | 携带幂等键和当前绑定修订号，保留业务数据 |
| 重试业务审计 | `POST /api/v1/platform/plugins/{pluginId}:retry-audit` | 单独授权 `plugins.retryAudit`。带当前插件修订 `If-Match`。每次最多投递 100 个已提交事件，按事件 ID 去重 |
| 上传预览 | `POST /api/v1/platform/plugins/package` | `multipart/form-data`，仅一个文件字段 `file`。返回包信息、菜单、接口、`sha256`、 `publisher` 和 `artifactDigest`。已安装时还返回 `installedVersion` |
| 登记 | `POST /api/v1/platform/plugins` | 请求字段为 `pluginId`、`version`、`artifactDigest`。自检后释放临时装配，状态为 `REGISTERED` |
| 启用 | `POST /api/v1/platform/plugins/{pluginId}:enable` | 重验制品、控制器映射和页面摘要，成功后进入 `ENABLED` |
| 诊断 | `GET /api/v1/platform/plugins/{pluginId}/diagnostic` | 检查制品兼容性、节点状态和待清理状态 |
| 停用 | `POST /api/v1/platform/plugins/{pluginId}:disable` | 先提交 `DISABLED`，再排空、卸载根 Feature。若超时，检查诊断并用新修订号重试停用 |
| 卸载 | `POST /api/v1/platform/plugins/{pluginId}:uninstall` | 先停用并完成清理。返回 `UNINSTALLED` 和新修订号 |
| 操作记录 | `GET /api/v1/platform/plugins/operations` | 可选 `pluginId`、`page`、`size`，从第 0 页开始，默认 20 条，最多 100 条 |

升级已有管理库时，[V1_0_42](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_42__plugin_uninstall_and_history.sql) 扩展状态约束并给操作记录增加索引。出现 `UNINSTALLED` 记录后，旧服务不认识该状态，切回旧服务前须评估管理库兼容性。

## 5. 从租户菜单访问插件

1. 登记完成后，平台把页面加入菜单清单，按请求方法、完整路径、匹配条件和处理器身份登记来源为 `OSGI` 的接口资源。在「设置 → 访问控制 → 权限管理」新建「授权访问」权限，点击「保存并配置资源」。在「菜单资源」勾选 `plugins/hello-spring/greeting` 并保存菜单关联，在「接口资源」搜索 `/plugins/hello-spring/greetings/hello`，将 `GET /api/v1/enterprises/{enterpriseId}/plugins/hello-spring/greetings/hello` 移到已选接口，确认保存。页面和查询可共用一个权限，维护操作可另建权限。若需独立撤销页面或查询访问，也可分成两项。
2. 在目标租户的角色管理中选择上述平台权限。登记阶段会把菜单合入平台清单，管理员原有布局和启停设置继续有效。插件停用时保留资源身份，导航隐藏页面，旧资源地址和操作请求立即失效。
3. 启用后打开「Spring 问候」，点击「中文问候」。页面模块与样式从主 Bundle 读取，导航只给出安装标识、修订、摘要和已声明的操作。浏览器在同源安全上下文中校验资源摘要，使用 Blob URL 加载。部署的 CSP 须允许相应脚本和样式，宿主不会主动放宽 CSP。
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
| `summer.http.endpoint@1` | Spring MVC 控制器生成的映射与字段契约 | 生成独立接口资源，检查身份、授权域、角色、委托范围和修订，按 Style 验证字段，包装响应 |
| `summer.data.resource@1` | Spring 主包声明逻辑表、字段、主键和读写操作 ID | 注入 `DataSource`、`JdbcTemplate`、`NamedParameterJdbcTemplate`、`JdbcClient`，按应用隔离存储，按租户绑定记录 |
| `summer.data.resource@2` | 在原有表声明上增加可空列、可选的回填值和可选的 `scope` 映射 | 装配时核对结构、范围约束及范围表业务写入的幂等回执与审计 |
| `summer.configuration.read@1` | 每个操作允许读取的字典和参数键 | 以本次调用者身份读取生效选项和经审查的整数，不提供草稿或令牌 |
| `summer.cache.detail@1` | 声明一个可按记录 ID 读取的 GET 操作、带归属的资源、版本列和投影字段 | 根据当前主体、安装与记录版本选择投影，复查授权和版本。列表不进入缓存 |
| `summer.task.handler@1` | 租户任务类型、参数定义、Spring 执行组件 | 按当前安装发布类型，生成表单，校验参数并处理调度、重试、超时和执行记录 |
| `summer.file.attachment@1` | 明细 ID、文件分类，分别声明上传、关联、列表、下载和删除 | 在宿主校验记录、附件身份和寿命，管理引用、文件传输、删除重试和孤儿清理 |

例如[问候页面](./examples/hello-spring/src/main/resources/ui/greeting.mjs)调用 `api.call('greet', { query: { name: 'Summer' } })`。宿主根据[声明](./examples/hello-spring/src/main/summer-plugin.json)和生成的操作契约补齐租户路径和请求头，校验后调用[控制器](./examples/hello-spring/src/main/java/example/springgreeting/GreetingController.java)。

Spring 插件可通过构造器或 `@Autowired` 注入本插件组件及 `RequestIdAccessor`。控制器使用标准映射注解，宿主调用前按 Summer 的 `@Field` 校验并绑定参数。返回 DTO、列表或标量，由宿主统一包装。宿主只接入同步 JSON 操作，不提供任意 Servlet 对象或宿主 Bean 查找。具体限制见[开发说明](./examples/hello-spring/README.md#3-声明与兼容范围)。

**数据存储。** 管理服务使用 `spring.datasource.url` 指向的 MySQL 库，`summer_plugin` 保存当前状态，`summer_plugin_release` 保存版本清单和快照，`summer_plugin_operation` 保存操作回执。JAR 文件保存在节点制品目录。应用业务表按[数据源管理](#数据源管理)保存的绑定选择。使用 `TABLE_PREFIX` 映射到同一库内的前缀表，使用 `SCHEMA` 映射到独立 schema。未绑定时可预览声明，不能确认安装数据插件。默认只核验结构，显式勾选初始化选项后才可创建缺失的表或 schema。卸载保留业务数据。读写操作集合变化会变更对应接口的资源指纹，须复核权限。详见[数据源配置与示例](./examples/plugin-data/README.md)及[ADR 0067](../adr/0067-plugin-data-source-isolation.md)。

### 定时任务

[定时任务示例与参数契约](./examples/task-example/README.md)展示一个插件提供多种任务类型。只提供定时任务的插件可以不声明页面和 HTTP 控制器。上传预览与详情列出任务类型和参数，只有平台域插件可以提供任务类型，启用后在「设置 → 平台与系统 → 定时任务」页面选择类型。安装插件不会自动创建计划，也不会授予任务菜单和接口权限。

停用插件会停止新调度，保留任务配置、手动暂停状态和执行历史。重新启用同一安装时只恢复有效计划。卸载后，原任务不会自动绑定到重装的插件。更换安装需重新建立并核对任务。

### 已发布配置

在包的 `extensions` 下按操作列出读取要求。以下片段对应[配置版资产台账](./examples/plugin-data/src/configured/summer-plugin.json)。预览与诊断显示申请的键和操作，不读取值。

```json
"summer.configuration.read@1": [
  { "id": "settings", "dictionaries": ["asset-category"], "parameters": ["asset.name.max-length"] },
  { "id": "create", "dictionaries": ["asset-category"], "parameters": ["asset.name.max-length"] },
  { "id": "rename", "parameters": ["asset.name.max-length"] }
]
```

Spring 通过构造器注入 `com.abluepoint.summer.plugin.spi.PublishedConfiguration`。调用 `dictionary("asset-category")` 获取当前允许的选项，以 `integer("asset.name.max-length")` 获取名称长度上限。不要保存该引用、传入调用者、切换线程或用前端选项代替服务端校验。

| 核对项 | 最小条件 |
| --- | --- |
| 业务调用 | 已安装并启用。当前角色拥有对应操作，令牌 GET 有 `enterprise.plugins.read`，其他方法有 `enterprise.plugins.write`。页面另需菜单授权 |
| 分类 | 当前主体具有 `platform.dictionary.read`、原 `GET /public/dictionaries/{code}` 资格及字典读取数据范围。只返回生效、已启用且对当前主体可见的公开项 |
| 长度 | 当前主体具有 `system.parameter.read` 或原资源认可的委托范围、原 `GET /api/v1/platform/system-parameters/{key}` 资格及参数读取数据范围。首批仅允许宿主明确声明的 `asset.name.max-length`，类型 `INTEGER`，范围 1–120 |
| 失效 | 角色、成员、接口或范围失效时拒绝。切换租户重新发起调用。选项或参数发生变化后刷新页面，写入时仍重新验证 |

平台参数和字典版本属于平台。切换租户后校验成员和操作资格，两个均有资格的租户可能看到同一生效值。不要为解决拒绝而分配平台管理员或扩大所有客户端的写范围。变更某个操作的读取键后复核该操作的新接口资源。默认 `summer-ui` 没有额外申请插件写权限。

**原接口权限与数据范围。** 读取字典和参数要同时拥有原接口以及关联的数据权限。宿主使用已登记的源接口 ID 计算数据范围，不会将台账的权限用于平台配置。调用者的身份和当前成员关系由服务端核验。专用令牌即便没有租户提示也必须具有实际的当前成员与角色资格。显式声明了可用租户时，仍受该范围约束。

### 业务表与写入

1. 首次安装前在「数据源管理」确认业务数据源、命名空间和初始化选项。已有表须满足声明和归属要求。旧表需要变更时，先独立备份、迁移和验证。安装不会按目标版本对旧表自动增列或回填。
2. 复核 OSGI 接口身份和关联数据权限，再显式启用。在「详情与诊断」查看已提交回执与待投递审计数。投递中断后可用「重试投递」，此操作需要 `platform.plugins.write` 及独立接口授权，不会重做业务写入。

上传预览和「详情与诊断」会显示范围表声明的负责人列和部门列。范围表的每次写入须使用一个 `Idempotency-Key`，限 1–128 个英文字母、数字、点、冒号、下划线或短横线。页面宿主为声明了幂等写入的操作生成键，本次挂载期间在网络中断或服务异常后手动重试相同提交会复用原键。宿主不主动重放写入。直连客户端自行保存键，重试须保留请求体、操作及当前安装修订。改换请求内容会发生冲突，撤权后不能用旧键取回回执。写入结果序列化后上限 60 KiB。独立库的投递故障可恢复，不能保证业务库与平台审计同时可见。

详见[范围版资产台账](./examples/plugin-data/README.md#范围版资产台账)及[数据范围与审计决策](../adr/0070-upgrade-and-authorize-plugin-data.md)。

### 明细读取和缓存

在 [2.1.0 清单](examples/plugin-data/src/extended/summer-plugin.json)中，`detail` 是专门的 GET 操作，只接受名为 `id` 的路径参数，使用 `pluginRecordId` 校验。其逻辑表必须声明 `summer.data.resource@2`、归属字段、`VARCHAR(64)` 主键和非空 `BIGINT` 版本列，并将 `detail` 列入表的 `read` 集合。每项投影最多 16 列，允许主键、版本和有界字符串、整数、布尔值。

```json
"summer.cache.detail@1": [
  { "id": "detail", "resource": "asset", "version": "version",
    "columns": ["id", "name", "category", "version", "owner_id", "department_id"] }
]
```

控制器按[示例](examples/plugin-data/src/extended/java/example/inventory/AssetDetailController.java)接收 `PluginAccess`，只能调用 `records.read(id)` 读取本次映射的记录。平台不会提供任意键访问、全局缓存清除或任意表访问。`plugin-user` 使用 USER 与 STRICT，本机试验值 15 秒，可用 `SUMMER_PLUGIN_DETAIL_TTL` 调整。命中时还要核对记录资格、实例、变更序号和版本，数据源不可验证时不会返回旧值。两列宿主标记与业务写入同事务更新，独立业务库无需等待管理库或 Redis 补偿。详见 [ADR 0072](../adr/0072-cache-scoped-plugin-details.md)。

### 资产附件

在文件管理的[文件存储策略](http://127.0.0.1:5174/platform/file-storage-policies)下配置「插件附件」。已有安装需要分别授权 `PUT` 和 `DELETE /api/v1/platform/file-storage-policies/plugin-attachments`。查看策略使用原来的 `GET /api/v1/platform/file-storage-policies`。新增时明确指定 `pluginId`、`category`、`repositoryId`、`folder`、`pendingMinutes`、`retentionDays` 和 `revision`。新增修订为 0，变更时使用当前修订。删除使用查询参数 `pluginId`、`category` 和 `revision`。仍有未清理对象时不能移除策略。

- 未关联时间可设 1–1,440 分钟，关联后保留时间可设 1–3,650 天。页面不预填期限。未配置时不启用该用途，修改策略不迁移旧文件，也不修改旧文件期限。不要把本机试验值当成正式保留政策。
- 按[附件示例](examples/plugin-data/README.md#明细与附件版-210)声明同一明细和分类的五种动作。每个操作 ID 都要出现在业务表的 `read` 和相关页面的 `endpoints` 中。每个附件操作都独立授权并关联记录数据范围，不能同时写业务表。
- 由 [Spring 控制器](examples/plugin-data/src/extended/java/example/inventory/AssetFileController.java)返回 `PluginFileRequest`，宿主校验操作、资产和附件引用。接口 JSON 上传包含 `name` 和 `content`，后者是最长 256 KiB 二进制数据的 Base64。上传需要幂等键。页面 SDK 从 `File` 封装内容，并在下载鉴权后生成短时浏览器下载地址。插件后端不接收文件字节、对象键或存储凭据。
- 每次请求都要匹配当前租户、安装、资产实例与上传者。暂存完成后还要显式关联。未关联或到期文件不可下载。删除请求先记录再执行，失败保留意图，任务默认每分钟扫描，单批最多 64 条。断开存储、摘要变化或目录不可用时保留待清理状态。详见 [ADR 0073](../adr/0073-control-plugin-attachments-and-configuration-reads.md)。

### 宿主注册扩展点

宿主实现 [ExtensionPoint](../../summer-plugin/src/main/java/com/abluepoint/summer/plugin/api/ExtensionPoint.java) 并登记 Spring Bean，或通过 `PluginRuntime.open` 的附加参数显式传入。用 `new Key("example.metrics", 1)` 标识主版本，清单写为 `example.metrics@1`，每个条目必须带唯一的 `id`。宿主适配器只在受信任的宿主代码中实现。静态预览会执行声明校验，因此 `validate` 只能解析和检查声明。`prepare` 在处理器就绪后取得快照，返回可关闭句柄。停用和失败按准备顺序的逆序关闭。新增适配器若对外提供行为，还应接入对应服务的发布、授权及撤销流程。

[注册决策](../adr/0069-version-plugin-extension-points-and-configuration-reads.md)和[本机验收](../acceptance/plugin-extensions/README.md)分别说明契约及实测范围。
