# Summer 插件扩展点清单与推进计划

2026-12-31 · P2 已完成本机验证 · 本文保留启动时的基线与验收条件。已按确认顺序推进，当前契约见[开发指南](../guides/summer-plugin.md)，实际授权、测试方式及回收状态见[验收记录](../acceptance/plugin-extensions/README.md)。

**本轮变更**　[ADR 0071](../adr/0071-install-spring-mvc-plugins-from-upload.md) 已生效。平台直接读取上传包，确认安装后单独启用。HTTP 统一使用 Spring MVC。旧服务入口、预登记审核清单、原地切换版本和目标版本预检已撤下。保留扩展点主版本、插件版本信息、数据资源和历史操作。

**首轮已完成本机验证。** 1.0.0 用两个临时租户和专用 Web 令牌跑完第四节。D4–D6 已建立版本化注册表，保留三个原有键。D7–D10 的 `summer.configuration.read@1` 已接入当前调用者及原资源资格，1.1.0 使用独立示例和模拟 JWT 验证。真实审核仅限 1.0.0，测试授权已回收。

**P1 第二轮**　[数据资源第二版](../adr/0070-upgrade-and-authorize-plugin-data.md)保留记录范围、业务写入幂等与审计补投。结构差异与迁移库保留单独验证，不从插件管理发起变更。[范围版台账](../guides/examples/plugin-data/README.md#范围版资产台账)按独立制品验证。

**P2 第三轮已完成本机验证。** [明细与附件版 2.1.0](../guides/examples/plugin-data/README.md#明细与附件版-210)在两个临时测试租户完成了真实 Web CRUD、撤权、停启、跨租户和文件传输。权限检查发现的嵌套读取差异已修复。跨库行标记、旧值隔离、Redis 故障和删除重试的验证方法见[第三轮验收](../acceptance/plugin-extensions/p2.md)。

**下一步需要满足的条件**

| 顺序 | 前提与验证目标 |
| --- | --- |
| 新版业务试用 | 确认试用范围、目标数据源和数据结构，核对配置接口和数据范围，提供旧资产与成员、任职的可信映射。按试用租户验证角色授权、写入回执和审计投递。没有依据的旧记录保持阻塞 |
| 缓存上线前 | 依据真实业务确定投影字段、容量和可接受的有效期。当前仅做用户级严格明细缓存，列表保持回源。跨节点共享需单独评估数据分级和隔离 |
| 附件上线前 | 由数据责任人明确每项文件分类、允许的仓库、保留期限、授权范围和清理异常处置人。只在本机独立测试库验证过，未配置真实客户存储 |
| P3 业务扩展 | 定时任务扩展点已接入。通知与事件契约还需确认投递对象、执行身份和编号规则 |
| P3 部署扩展 | 确认租户开通模型、制品来源责任、多节点拓扑和回退流程。页面插槽需先确定具体宿主页面和允许位置 |

## 一、当前扩展点

从最初的三个键扩展到七类契约、八个版本键。由 [ExtensionRegistry](../../summer-plugin/src/main/java/com/abluepoint/summer/plugin/internal/ExtensionRegistry.java) 统一校验，未知键会使整包校验失败。

| 声明键 | 开发者交付 | 平台负责 | 边界与示例 |
| --- | --- | --- | --- |
| `summer.ui.menu@1` | 菜单、React 页面、可选样式、允许调用的操作 ID | 合并菜单、按权限下发导航、校验资源摘要、按需加载与卸载 | [PluginPageHost](../../summer-ui/src/menu/PluginPageHost.tsx) 提供独立页面和 `api.call`。尚无向宿主既有页面插入按钮、字段或区块的协议 |
| `summer.http.endpoint@1` | 由 Spring MVC 控制器注解生成的接口声明 | 登记 OSGI 接口资源、按授权域和操作鉴权、校验字段和修订、包装响应 | [Spring 示例](../guides/examples/hello-spring/README.md) 支持同步 JSON 请求。菜单可见和接口可调用分别判定 |
| `summer.data.resource@1` | 逻辑表、列、主键、可读写的操作 ID | 注入受控数据源和 Spring JDBC 组件，按应用分配表前缀或独立 Schema，租户表绑定 `tenant_id` | [资产台账](../guides/examples/plugin-data/README.md) 支持单表参数化读写与事务。第 1 版仅含租户隔离 |
| `summer.data.resource@2` | 业务表结构、负责人和部门映射 | 校验归属、条件查询与写入、幂等回执和审计 | [范围版](../guides/examples/plugin-data/README.md#范围版资产台账) |
| `summer.configuration.read@1` | 操作可读的字典与参数键 | 原接口和关联数据范围双重授权 | [配置读取](../guides/summer-plugin.md#已发布配置) |
| `summer.cache.detail@1` | 独立明细操作、记录版本、投影列 | 主体隔离、同事务记录身份和变更序号 | [明细缓存](../adr/0072-cache-scoped-plugin-details.md) |
| `summer.task.handler@1` | 租户任务类型、类型化参数及执行组件 | 按安装绑定、动态表单、Quartz 调度、重试、超时和历史 | [任务示例与契约](../guides/examples/task-example/README.md) |
| `summer.file.attachment@1` | 明细、文件分类及五种授权动作 | 受控文件引用、策略、到期和删除补偿 | [受控附件](../adr/0073-control-plugin-attachments-and-configuration-reads.md) |

**配套能力。** Felix 管理 Bundle，Spring 负责独立容器与注入。上传预览、安装、启停、卸载、诊断和操作记录由平台统一管理。这些能力不重复计算为扩展点。管理入口沿用两个独立功能菜单，[插件列表](http://127.0.0.1:5174/plugins) 与 [数据源管理](http://127.0.0.1:5174/plugin-data-sources)。后者的绑定由管理库存储，连接测试和保存不建表，解除绑定和卸载不删业务数据。

实施依据见 [Spring 控制器决策](../adr/0066-spring-mvc-plugin-controllers.md)、[数据源隔离决策](../adr/0067-plugin-data-source-isolation.md) 和 [数据源管理决策](../adr/0068-manage-plugin-data-sources.md)。

## 二、启动时的事实（历史基线）

| 核对项 | 已确认的状态 | 对排期的影响 |
| --- | --- | --- |
| 可用制品 | 启动时的 `management-check` 依赖旧服务，仅保留历史登记与诊断。`plugin-data` 是当前 Spring MVC 示例 | 使用指定测试包，绑定隔离业务表，验收后回收测试绑定和授权 |
| Web 写入 | 本机 `summer-ui` 注册记录、[客户端申请范围](../../summer-ui/src/auth/oidc.ts) 和[默认登记配置](../../summer-manage-server/src/main/resources/application.yml) 都有 `enterprise.plugins.read`，均缺 `enterprise.plugins.write`。[分发器](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/infrastructure/permission/PluginHandlerMapping.java) 对租户非 GET 操作检查写范围 | 仅给角色勾选接口不能解决 Bearer 写请求的 403。需要分别核对客户端登记、实际授权令牌和角色 |
| 验收覆盖 | 已有 MySQL 双模式、事务回滚与跨租户隔离实测。管理页面已验证预览、绑定和重启回读。[HTTP 测试](../../summer-manage-server/src/test/java/com/abluepoint/summer/sample/plugin/PluginDataHttpTest.java) 使用模拟 JWT，[页面测试](../../summer-ui/scripts/verify-plugin-pages.mjs) 使用模拟响应 | 尚缺使用真实租户、真实令牌和同一个已安装台账包的完整业务验收 |
| 宿主服务 | [SpringBundle](../../summer-plugin-spring/src/main/java/com/abluepoint/summer/plugin/spring/internal/SpringBundle.java) 按需提供请求编号和 JDBC。当时的 HTTP 分发器拒绝 `PluginAccess.read`。宿主虽有字典、参数、存储、缓存、任务等服务，插件尚未取得这些服务的受控调用接口 | 先定义带调用身份的最小服务接口，不能把宿主容器交给插件 |
| 新类型接入 | [设计稿第 3 节](./osgi-plugin-design.md)提出了 `ExtensionPoint<T>`。当时的校验器只列举三个键，逻辑分布在包校验、发布、Spring 装配和菜单代码中 | 增加第四类声明前，先用现有声明做兼容回归，验证注册、失败清理与停用 |

## 三、首轮执行顺序与验收依据

按一名全职工程师、平台管理员和验收人员在指定环节配合估算。D1 为启动后的第一个工作日，不预设具体人员或上线日期。审批等待不计入开发工时，未获授权时可以先做第二项和第三项的自动化测试。

| 时间与负责人 | 交付内容 | 完成条件 |
| --- | --- | --- |
| D1–D3，平台管理员、认证与前端开发 | 在指定开发租户完成 `plugin-data` 制品核对和上传、数据源绑定、Web 写委托和角色授权。补齐缺少范围、接口未授权、绑定缺失的分类提示 | 按第四节逐项验收。旧客户端、非目标角色和其他租户权限保持原状，测试数据有清理记录 |
| D4–D6，插件框架开发 | 建立按名称和主版本查找的扩展点注册表。先迁移三个现有键的解析与校验，继续沿用原发布和权限服务 | Spring 问候和资产台账可正常装配，旧服务包拒绝激活。相同声明的资源身份不变，未知版本和重复贡献被拒。用测试扩展点验证准备失败会逆序清理 |
| D7–D10，平台服务开发与验收 | 加入只读的已发布字典和参数服务。示例从已授权字典选择分类，从参数读取资产名称的业务长度上限。使用现有表结构即可先验证展示与校验 | 新版示例可读取声明内的有效值。草稿不生效，发布、回退和撤权后读到正确结果。缺少授权、未声明键、敏感参数和失效调用全部拒绝 |

**首轮兼容约束。** 不改变既有插件 ID、菜单 ID、OSGI 资源来源及修订检查。组件在插件停用时释放，新增接口独立授权。新增持久管理能力继续使用功能菜单。新包的安装和角色分配由有权人员执行，不在安装时自动授予业务权限。

## 四、真实租户验收清单

以[资产控制器](../guides/examples/plugin-data/src/main/java/example/inventory/AssetController.java)为准，接口前缀是 `/api/v1/enterprises/{enterpriseId}/plugins/plugin-data`。设计稿中提到的详情接口和负责人字段属于后续示例。

| 场景 | 操作与预期结果 |
| --- | --- |
| 只授菜单 | 允许加载 `plugins/plugin-data/inventory`，直接请求 `GET /assets/list` 被拒 |
| 只授列表接口 | 导航隐藏页面，使用有效安装标识、修订和读取范围直接请求列表可成功 |
| 只读角色 | 菜单与列表可用，新增、改名、删除被拒。即使有写范围也不能绕过角色 |
| 写角色缺少写范围 | 同一成员即使获授写接口，携带只读 Bearer 令牌仍被拒，数据库无变化 |
| 写角色和写范围均有效 | `POST /assets/create` 新增一条，`PUT /assets/{id}` 改名并增加版本号。旧版本写入不生效，`DELETE /assets/{id}` 使用当前版本后删除成功 |
| 跨租户与撤权 | 两个租户使用相同业务 ID，分别核对列表、改名和删除。撤销写权限后原页面提交被拒，数据保持原状 |
| 停用与恢复 | 停用后旧页面资源和接口不可用。重新启用后旧修订请求被拒，新修订只保留仍有效的授权。两种存储模式分开验证 |

先用同一角色对照只读令牌与读写令牌，再用同一读写令牌对照角色撤权前后的结果。为新增写范围单独记录授权对象、启用方式和撤回方式，避免批量放宽现有客户端。保留脱敏的请求编号、操作、HTTP 状态、业务返回码、记录版本及数据库读回结果。回收本轮创建的临时授权与绑定，核对没有误删原角色、业务记录或既有插件。

## 五、后续优先级与复用路径

插件向平台贡献新行为时才考虑新增声明键，例如让调度器发现一个任务处理器。插件消费平台现有服务时，优先提供可注入的受控接口，例如读取已发布字典。建议先在下表的宿主能力上做适配，避免为每个插件复制一套存储、授权和消息服务。

| 优先级 | 交付项与责任方向 | 可复用的实现 | 交付前要证明什么 |
| --- | --- | --- | --- |
| P1，首轮 | 框架与配置模块提供已发布字典、非敏感系统参数 | [PublishedDictionaryReader][dict]、[PublishedParameterReader][param]、[ConfigurationActionAccess][config] | 请求同时满足插件声明、当前操作权限和原资源资格。宿主从调用上下文取得身份。不能由插件传入用户、租户或令牌 |
| P1，第二轮 | 数据模块单独验证结构差异和可恢复的增列 | [PluginTables][tables]、[数据源绑定服务][db] | 依照 ADR 0071 停止在线换版。管理接口只核对装配条件，已有业务表变更须独立验证 |
| P1，第二轮 | 权限模块将插件逻辑资源接入本人、部门、部门及下级、指定部门范围 | [DataResourceRegistry][registry]、[DataReadService][read]、[DataOperationExecutor][write]、[PluginSql][sql] | 新版台账加入负责人和部门字段，先补齐旧记录归属。查询、总数、分页及更新、删除都受范围限制。声明启用范围后，无匹配授权时结果为空且写入被拒 |
| P1，第二轮 | 平台与数据模块补齐业务写入幂等、业务审计和诊断 | [插件生命周期协调器][lifecycle]、[CustomerAuditService][audit]、[审计发件箱][outbox] | 同一请求重试一次只新增一条资产。审计可区分谁、在哪个租户、通过哪个插件版本执行了哪个操作。回滚不能留下成功记录 |
| P2，已验证 | 缓存模块提供插件专属缓存 | [SummerCacheManager][cache]、[CacheScope][scope] | 两插件、两租户、不同用户用相同键不串值。写后、撤权、重装、停用及 Redis 失联时验证结果。插件不能全局清缓存 |
| P2，已验证 | 存储模块支持资产附件 | [FileRepositoryRegistry][files]、[FileStoragePolicies][policies] | 附件和业务记录分别授权，下载时再次校验。删除与事务失败有一致的补偿策略。插件只持有文件引用 |
| P3，已实现 | 插件定时任务 | [任务注册表][tasks]、[执行器](../../summer-plugin/src/main/java/com/abluepoint/summer/plugin/spi/PluginTask.java) | 展示参数并验证执行、重试、停用、恢复和卸载隔离 |
| P3，按业务需求 | 领域事件、站内消息、邮件通知与业务编号 | [TrustedTaskRegistry][tasks]、[RegisteredTaskHandler][handler]、[系统消息][messages]、[业务编号][numbers] | 用到期提醒验证定时执行、停用撤销、失败补偿与重复投递去重。任务以受控执行身份运行，不复用浏览器令牌 |
| P3，按部署需求 | 租户开通、多节点发布、宿主页面插槽 | [插件设计方案][design]、[菜单与页面决策][pages] | 分开管理租户开通与成员授权。多节点发布验证修订一致、部分失败回退。插槽只开放明确定义的位置和参数 |

### 三个设计问题与适用边界

1. **业务授权和宿主能力授权分开。** 字典和参数读取器有自己的平台权限与数据范围检查。优先验证普通租户成员是否具备原资源读取资格。若业务需要面向租户公开一小部分配置，再设计明确授权的发布投影，禁止借平台管理员身份代读。
2. **记录范围放到数据访问层。** 基础版台账主键只有租户和业务 ID，不能据此推断负责人。[宿主范围谓词][read] 依赖特定业务列。应复用范围计算结果，按插件声明的列映射生成参数化条件，在数据库分页和计数之前执行。旧插件保持原有语义，新范围通过版本化契约显式开通。
3. **独立数据源要单独验证事务一致性。** 宿主 [DataOperationExecutor][write] 使用独立事务，插件使用其绑定数据源的 JDBC 事务。业务写入、行标记和审计待投递记录在业务库同一事务中提交。管理库审计按幂等键补投。明细每次读取都核对当前行标记和权限，授权结论不缓存。文件操作单独持久化待清理状态。跨库处理不承诺原子性。

## 六、首轮交付判断

- 资产台账验收表有真实 Web 请求和数据回读证据。只有模拟 JWT 或浏览器回放时，登记为部分完成。
- Spring 问候和资产台账使用同一套扩展点注册机制，原有三个声明键、菜单布局及已撤销的接口授权保持原语义。拒绝旧激活器或无 Spring 后端的 HTTP 操作。
- 字典和参数能在当前授权下读取，停用、切租户和撤权后旧调用均失效。若平台授权不允许读取，应保留拒绝结果并记录需开通的最小范围。
- 用当前工作树复查模块、管理服务、独立插件包和浏览器回归。保留测试结果并更新[开发指南](../guides/summer-plugin.md)。本计划不代表已发布版本或已分派的工单。

[dict]: ../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/dictionary/PublishedDictionaryReader.java
[param]: ../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/systemparameter/PublishedParameterReader.java
[config]: ../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/configuration/ConfigurationActionAccess.java
[tables]: ../../summer-plugin-spring/src/main/java/com/abluepoint/summer/plugin/spring/internal/data/PluginTables.java
[db]: ../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/plugin/PluginDataSources.java
[registry]: ../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/application/data/DataResourceRegistry.java
[read]: ../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/application/data/DataReadService.java
[write]: ../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/application/data/DataOperationExecutor.java
[sql]: ../../summer-plugin-spring/src/main/java/com/abluepoint/summer/plugin/spring/internal/data/PluginSql.java
[lifecycle]: ../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/plugin/OsgiPluginOperations.java
[audit]: ../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/customer/CustomerAuditService.java
[outbox]: ../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/auditledger/AuditOutboxStore.java
[cache]: ../../summer-cache/src/main/java/com/abluepoint/summer/cache/SummerCacheManager.java
[scope]: ../../summer-cache/src/main/java/com/abluepoint/summer/cache/CacheScope.java
[files]: ../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/storage/FileRepositoryRegistry.java
[policies]: ../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/storage/FileStoragePolicies.java
[tasks]: ../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/task/TrustedTaskRegistry.java
[handler]: ../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/task/RegisteredTaskHandler.java
[messages]: ../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/identity/SystemMessages.java
[numbers]: ../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/numbering/BusinessNumbers.java
[design]: ./osgi-plugin-design.md
[pages]: ../adr/0062-install-plugin-pages-with-bundles.md
