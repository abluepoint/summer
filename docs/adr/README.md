# 架构决策索引

按主题汇总 Summer 的架构决策。每组先给出合并后的结论，再列出原始 ADR，便于查阅理由、取舍和变更历史。术语见 [CONTEXT](../../CONTEXT.md)，分阶段的实现与验收记录见[现状与目标差异](../architecture/现状与目标差异.md)。

## 决策清单

| 主题 | 要解决的问题 |
| --- | --- |
| [框架与构建](#框架与构建) | 实现、装配、依赖和产品代码分别放在哪里？ |
| [请求字段与校验](#请求字段与校验) | 谁校验输入？省略、空值、空数组和同名参数如何处理？ |
| [统一响应与日志](#统一响应与日志) | 如何判断成功、处理异常、决定是否重试和追踪失败？ |
| [数据访问与缓存](#数据访问与缓存) | 何时用 SQL 模板？缓存命中后还要检查什么？ |
| [管理端与客户资源](#管理端与客户资源) | 前端工程如何复用？如何区分客户与登录账号？ |
| [认证与会话](#认证与会话) | 浏览器如何登录？会话、令牌、撤销和诊断访问如何配合？ |
| [企业成员与组织](#企业成员与组织) | 如何确定租户边界、成员资格和当前组织？ |
| [权限与数据范围](#权限与数据范围) | 谁定义权限？如何判断菜单、接口和记录的访问资格？ |
| [菜单与导航](#菜单与导航) | 谁维护菜单布局？如何区分平台与租户入口，何时刷新？ |
| [系统参数与业务字典](#系统参数与业务字典) | 参数和字典分别如何管理、发布、回滚与读取？ |

原始记录中，`0025` 分别涉及企业组织和二级缓存，`0027` 分别涉及授权变更和字典快照。引用时请带上主题或使用文件链接。文中的“实现差异”说明原决策与后续代码、指南或规格之间的差别。

## 框架与构建

**按职责选择模块。** 实现一项能力、把它装配进应用、让使用方引入依赖，分别由三个层次承担。

| 问题 | 合并后的决策 | 原始 ADR |
| --- | --- | --- |
| 能力如何命名和接入 | 请求能力统一称为 Summer MVC，使用 `summer-mvc-*` 和 `summer.mvc.*`。能力模块提供实现和 API，自动配置模块负责条件装配，Starter 组合依赖。 | [0001 · MVC 命名](0001-use-mvc-as-canonical-capability-name.md) [0002 · 能力分层](0002-separate-capability-assembly-and-entry-points.md) |
| 共享契约与代码放在哪里 | Common 仅承载跨能力稳定契约。外层按职责分包，框架区分 API、SPI 和内部实现。简单业务按技术职责分层，复杂业务把策略和状态约束放入领域层。 | [0003 · Common 边界](0003-keep-summer-common-narrow.md) [0034 · 包结构](0034-organize-packages-by-responsibility-and-role.md) |
| 如何管理构建和版本 | Gradle Settings 聚合项目，根构建维护公共规则，版本目录管理内部版本，`summer-dependencies` 发布对外版本约束。移除旧 Maven 父模块。 | [0011 · Gradle 构建](0011-do-not-model-a-maven-parent-in-gradle.md) |
| 版本化扩展和配置读取如何授权 | 宿主按名称与主版本校验，按操作限定已发布字典和非敏感参数，复核当前调用资格。 | [0069 · 扩展点与配置](0069-version-plugin-extension-points-and-configuration-reads.md) |
| 定时任务由谁管理 | 平台角色控制菜单和接口，平台插件声明任务类型及参数。 | [0075 · 平台定时任务](0075-platform-scheduled-tasks.md) |
| 插件如何访问附件和已发布值 | 每次核验调用主体、记录与文件归属。按原配置接口核对数据范围，独立存储保留可重试的删除意图。 | [0073 · 附件与配置权限](0073-control-plugin-attachments-and-configuration-reads.md) |
| 如何缓存插件明细 | 按已授权记录的实例和变更序号选择宿主序列化投影，列表不缓存。 | [0072 · 插件明细缓存](0072-cache-scoped-plugin-details.md) |
| 如何安装和维护插件 | 上传主 JAR 并确认回显，安装后单独启用。HTTP 由 Spring MVC 提供，保留历史和业务授权边界。 | [0071 · 上传安装 Spring MVC 插件](0071-install-spring-mvc-plugins-from-upload.md) |
| 插件如何开发 Spring 接口 | 构建时从控制器生成声明，安装时复核映射，每个插件拥有独立的 Spring 容器。接口继续走宿主鉴权与字段校验。 | [0066 · Spring MVC 插件](0066-spring-mvc-plugin-controllers.md) |
| 工具是否随框架交付 | Automator 独立维护，排除在运行时框架、Starter 和本仓库 Gradle 构建之外。 | [0012 · Automator](0012-keep-automator-outside-the-framework-repository.md) |

## 请求字段与校验

**先声明输入，再判断业务条件。** 传输层校验字段及结构，服务层判断权限、资源归属、幂等和并发版本。新增字段时一并核对路径、查询、表单、JSON、可选参数和兼容别名。

| 问题 | 合并后的决策 | 原始 ADR |
| --- | --- | --- |
| 校验覆盖哪些输入 | `@Field` 和 `@FieldList` 覆盖查询、表单、JSON 及适用的路径变量。0013 将 0005 的传输字段校验扩展到 JSON 和路径变量。DTO 绑定与 Bean Validation 继续独立执行。 | [0005 · 校验分工](0005-keep-parameter-contracts-alongside-bean-validation.md) [0013 · 输入范围](0013-expand-parameter-contracts-to-json-and-path.md) |
| 如何判断必填和空值 | 使用字段契约时拒绝未声明的字段。默认必填（`required=true`）且拒绝显式 null（`nullable=false`）。应用以具名 Style 复用格式和范围规则，0022 取消了 0017 中预注册名称的安排。 | [0017 · 字段契约](0017-simplify-configuration-with-explicit-field-contracts.md) [0022 · Style 注册](0022-define-styles-without-builtin-names.md) |
| 从哪里取值 | 默认按字段实际出现的位置推断来源。同一字段命中多个来源时拒绝请求。路径只接受单值。 | [0018 · 来源推断](0018-infer-field-sources-automatically.md) |
| 如何接收对象数组 | 集合项使用 `Field[]`，查询和表单索引从 0 连续排列，JSON 按数组长度读取。0019 将 0017 的默认最少数量从 0 调整为 1。 | [0019 · 集合数量](0019-reject-empty-field-lists.md) |

**实现差异。** 0018 曾排除手动指定来源，0019 曾一律拒绝空数组。按[业务接口校验指南](../guides/business-fields-and-options.md)和[当前校验器](../../summer-mvc/src/main/java/com/abluepoint/summer/mvc/interceptor/FieldValidationInterceptor.java)，当路径表示旧值、正文表示新值时，可用 `sources` 分别限定来源并指定不同导出名。允许清空的对象数组显式使用 `minSize = 0`，默认仍拒绝 `[]`。

## 统一响应与日志

**客户端先读 HTTP 状态，再读顶层整数 `code`。** 同为 HTTP 409，`31502` 表示参数键重复，`31503` 表示版本过期。后者可读取最新版本并保留草稿，重新保存须由用户确认。

| 问题 | 合并后的决策 | 原始 ADR |
| --- | --- | --- |
| 谁包装响应 | Common 定义 `ApiResponse<T>`，MVC 对普通业务值包装一次，Security 复用失败结构。OAuth/OIDC、Actuator、文件、Range 和显式原始响应保留各自契约。 | [0008 · 默认包装](0008-use-a-default-unified-response.md) |
| 哪些字段有效 | 顶层为 `code`、`data`、`requestId`、`timestamp`。有正文的成功使用 2xx 和 `10000`。失败使用 4xx 或 5xx，`data.error` 含消息、恢复动作和字段明细。204、205、304 不生成正文。 | [0052 · 顶层返回码](0052-use-top-level-response-code.md) [0053 · 错误与恢复](0053-enforce-return-code-contracts.md) |
| 如何分配返回码 | `10001–19999` 为请求与参数错误，2 万段为认证与权限，3 万段为资源与状态，4 万段为系统与依赖。MVC 先按具体返回码再按类别映射 HTTP 状态，同义才可共用编号。 | [0009 · 编号分段](0009-reserve-the-summer-error-namespace.md) |
| 何时返回，何时抛出 | 0051 把旧 `Results` 工厂合入 `ApiResponse`，补充了 0035 的异常处理路径。写入前可直接返回失败。需要回滚时让 `SummerException` 穿过事务边界。两条路径保持相同的外部错误语义。 | [0035 · 统一异常](0035-reuse-summer-exception-for-application-failures.md) [0051 · 响应工厂](0051-merge-results-into-api-response.md) |
| 如何关联请求和日志 | MVC 生成或规范化 `requestId`，通过请求属性、`X-Request-Id` 和 MDC 关联。语言与身份使用框架原生上下文。HTTP 适配层生成快照，日志模块只负责输出。请求日志和操作日志按可用信息关联返回码、消息键与恢复动作。 | [0010 · 请求上下文](0010-use-framework-native-request-contexts.md) [0020 · 日志职责](0020-separate-http-request-logging-responsibilities.md) |
| 谁管理请求体 | 0021 取代 0010、0013 的手动缓存开关。MVC 按需提供完整请求体，字段校验与日志复用。正文日志默认关闭，开启后只对日志副本脱敏和限长。 | [0021 · 请求体缓存](0021-manage-request-body-caching-automatically.md) |

**兼容边界。** 0051 中的顶层 `success`、`error` 已由 0052 替代。只有缺少顶层 `code` 才读取旧结构，旧失败中的 `error.code = 10000` 对应现行参数错误 `10003`。0016 中旧参数错误示例也按此理解。恢复动作只提供建议，禁止自动重放写请求。必填幂等键缺失用 `11805`，同键不同请求用 `30002`。详见[返回码对照表](../guides/return-codes.md)、[升级指南](../guides/exception-unification-migration.md)和[操作日志](../guides/operation-log.md)。

## 数据访问与缓存

**先确认当前请求可见的记录，再决定能否复用缓存。** 业务数据缓存和授权判断各有自己的有效期及校验条件。

| 问题 | 合并后的决策 | 原始 ADR |
| --- | --- | --- |
| 如何升级和授权插件业务表 | 在线换版已撤下。按当前主体和部门约束读写，业务库原子保存回执，平台按事件 ID 接收审计。 | [0070 · 插件数据升级与授权](0070-upgrade-and-authorize-plugin-data.md) |
| 谁配置插件数据源 | 管理员在「插件管理 → 数据源管理」维护持久化绑定。装配时读取当前有效修订。 | [0068 · 插件数据源管理](0068-manage-plugin-data-sources.md) |
| 插件如何访问业务数据 | 在插件 Spring 容器内注入受控数据源。宿主按应用选择表前缀或独立 schema，并按操作和当前租户限制访问。 | [0067 · 插件数据源](0067-plugin-data-source-isolation.md) |
| 何时使用 SQL 模板 | 实体写入与简单 CRUD 优先使用 Repository，复杂读模型使用 SQL template。结果投影留在模板内部，支持标量、Map、Record 或构造器 DTO、接口投影和原始 Tuple。 | [0006 · 复杂查询](0006-use-sql-templates-for-complex-reads.md) [0007 · 结果投影](0007-keep-result-projection-inside-sql-templates.md) |
| 缓存命中是否访问 Redis | Summer Cache 沿用 Caffeine 一级缓存、Redis 二级缓存和版本失效机制。0049 将每次读取都访问 Redis 的要求改为后台维护版本。严格读取由调用方提供当前权威版本证明。 | [0025 · 二级缓存](0025-versioned-two-level-parameter-dictionary-cache.md) [0049 · Summer Cache](0049-extract-summer-cache.md) |

业务写入与缓存版本推进同事务提交。各节点分别清除本地过期数据，旧的授权结果不能代替本次请求的权限判定。缓存版本可合并投递，业务审计和领域事件仍逐条保留。升级时核对[新旧缓存键空间](../guides/summer-cache.md)。

## 管理端与客户资源

**管理页面统一在 `summer-ui/` 交付。** 同一前端可以承接多个产品页面，各产品继续按自己的服务端契约处理数据和身份。

| 问题 | 合并后的决策 | 原始 ADR |
| --- | --- | --- |
| 复用哪套前端 | 采用官方 Arco Design Pro React/Vite 基线，前端独立构建。开发示例的 Mock 不接管业务和认证请求。身份管理复用同一工程，0023 取代独立 `aict-identity` 和 Vben 方案。 | [0014 · Arco 基线](0014-use-official-arco-design-pro-as-summer-ui-baseline.md) [0023 · 身份管理前端](0023-consolidate-identity-frontend-in-summer-ui.md) |
| 如何定位示例客户资料 | Customer 在存续期间使用不可变的 `username` 定位。邮箱是可修改的联系方式，`customerId` 只用于内部持久化。客户资源的启停与登录账号的认证状态相互独立。 | [0016 · 客户标识](0016-identify-customers-by-username.md) |

## 认证与会话

**浏览器登录会话与 API 令牌各有期限。** 勾选“记住我”后，浏览器可保留七天登录状态，访问令牌的期限仍为 15 分钟。

| 问题 | 合并后的决策 | 原始 ADR |
| --- | --- | --- |
| 谁签发令牌 | Summer Security 的授权服务按需启用，默认关闭。生产接入持久化客户端、实际身份源及可轮换密钥。 | [0004 · 授权服务](0004-include-an-optional-authorization-server.md) |
| 浏览器如何登录 | `summer-ui` 作为公开客户端使用 OIDC 授权码和 PKCE。访问令牌与 ID Token 仅保存在内存，期限为 15 分钟，不发放刷新令牌。 | [0015 · PKCE 登录](0015-use-spring-security-public-client-pkce-for-summer-ui.md) |
| 桌面文件同步如何登录 | Summer Client 通过系统浏览器完成 PKCE 授权。按服务记住桌面登录七天，网页空闲超时不影响已授权的桌面会话，项目权限和映射在同步前校验。退出仅撤销该服务的桌面授权。 | [0055 · 桌面同步授权](0055-native-sync-oauth.md) [0057 · 桌面账号](0057-desktop-account-login.md) [0058 · 记住桌面登录](0058-remember-desktop-login.md) |
| 桌面端如何自动配置连接 | 浏览器单独授权后，按当前账号和租户权限登记运行时或网络客户端。保留已有文件授权、凭据和服务器策略。 | [0061 · 桌面连接自动配置](0061-desktop-connection-setup.md) |
| 远端 Summer 如何连接桌面 | 客户端主动发起配对。服务端审核及选择监听端口，桌面确认本机目标。双方只启用规则名和协议一致的转发。 | [0063 · 桌面主动配对](0063-desktop-network-pairing.md) |
| 如何隔离 Cookie 和 Bearer | Spring Session 持有完整登录上下文，索引负责校验有效性。Cookie 写请求执行 CSRF 校验。无效 Bearer 不回退到 Cookie 身份。 | [0029 · 共享登录](0029-share-servlet-login-context-and-isolate-bearer-authentication.md) |
| 何时过期 | 0050 更新 0015 和 0029 的会话策略。默认按 30 分钟空闲期处理。勾选“记住我”后，从全部验证通过起固定七天，活动不延长截止时间。 | [0050 · 记住登录](0050-remember-browser-login-for-seven-days.md) |
| 如何访问 Redis 诊断 | 通过同源只读接口访问，服务端验证诊断读取资格。仅返回允许的指标和安全原因，凭据、地址和驱动异常留在服务端。 | [0024 · Redis 诊断](0024-session-protected-redis-diagnostics.md) |

**实现差异。** 0029 早期描述的令牌独立到期规则不能直接用于共享 Redis 登录的控制台。按[会话绑定指南](../guides/summer4-session-25.md)，撤销登录后，绑定该会话的控制台令牌在下次校验时失效。应用的 `client_credentials` 令牌仍独立于浏览器会话。

## 企业成员与组织

**先确定客户对应的租户和访问资格，再判定角色与记录范围。** 一个账号有自己的个人客户身份，也可以是多家企业的成员。

| 问题 | 合并后的决策 | 原始 ADR |
| --- | --- | --- |
| 如何选择租户 | 客户分为个人客户和企业客户，每个客户对应一个租户。个人客户仅限账号本人，企业客户要求有效成员关系。 | [0054 · 客户与租户](0054-align-customers-and-tenants.md) |
| 家庭如何管理 | 家庭客户使用独立租户，复用成员和授权，加入家庭需本人确认。 | [0059 · 家庭客户](0059-family-customers.md) [0060 · 平台家庭管理与家庭用户权限](0060-platform-family-management.md) |
| 哪个标识决定数据归属 | `tenantId` 关联租户内数据。客户与租户一一对应，企业标识只关联企业资料。 | [0056 · 分离客户、租户与企业](0056-separate-customers-tenants-and-enterprises.md) |
| 组织归属如何确定 | 组织以租户为边界。组织、成员任职和当前组织选择持久化。选择组织时检查企业、成员、组织及任职关系是否有效。 | [0025 · 企业组织](0025-persist-enterprise-organization-context.md) |
| 角色能否替代成员资格 | 成员绑定实际登录主体。新增角色不创建或恢复成员，新增普通成员也不自动授予角色。创建企业时，创建者的初始成员和限定管理授权在创建事务中建立。 | [0032 · 成员与目录](0032-persist-enterprise-members-and-organization-context.md) |

当前选中的组织决定操作上下文。[部门数据范围](#权限与数据范围)计算使用当前租户内的全部有效任职，不能只看选中的组织。

## 权限与数据范围

**按业务操作定义权限，按资源逐项检查。** “查看订单”可以同时绑定菜单、列表接口和详情接口。能进入页面不代表能调用审核接口，能查询订单也不代表能修改同一条记录。

| 问题 | 合并后的决策 | 原始 ADR |
| --- | --- | --- |
| 谁维护权限 | 平台管理权限与权限组，租户从平台目录为本域角色选择权限并分配人员。历史租户授权只能在原角色保留或移除。权限组用于分类，不产生授权继承。 | [0039 · 权限模型](0039-manage-permissions-independently-of-resources.md) [0043 · 平台定义权](0043-platform-only-permission-management.md) |
| 如何判断资源访问 | 未绑定权限的业务接口默认拒绝。公开、登录、授权三种访问方式由权限声明。同一资源的关联权限访问方式一致，满足任一有效关联即可通过该项检查。身份、租户、OAuth 范围等条件仍独立校验。 | [0030 · 默认拒绝](0030-deny-unassigned-users-and-align-configurable-resource-grants.md) [0046 · 资源绑定](0046-bind-resources-to-business-permissions.md) |
| 哪些记录可访问 | 权限和数据范围分别授予角色。适用范围取并集，再与租户及业务限制相交。已接入行级过滤的操作没有适用范围时按空范围处理。0040 移除旧管理入口，保留记录过滤。 | [0040 · 旧策略退役](0040-retire-legacy-data-scope-management.md) |
| 授权变更何时生效 | 事务提交后，后续请求按当前授权判定。审计与变更事件同事务写入，节点通过 Redis Stream 各自消费并清理本地投影。授权事件管理页面、人工重试和解释接口退役，内部投递与自动重试保留。 | [0027 · 授权变更](0027-versioned-authorization-change-stream.md) [0041 · 事件入口退役](0041-retire-authorization-event-management.md) |

**数据范围。** 预设范围包括本人、本部门、本部门及下级、指定部门、当前租户全部。指定部门只包含明确选中的部门。查询与修改可以使用不同范围。

**替代关系。** 0039 保留 0030 的默认拒绝，取消用接口标识充当权限码的做法。0043 将定义权收回平台。0046 进一步取代 0039、0043 中把权限划分为接口、菜单和数据三类的约定。迁移时按原角色和资源关系保持授权，不能凭同名或同组扩大访问。

## 菜单与导航

**平台维护清单与布局，当前身份决定可见项，前端负责解析路由与组件。** 仅用于展开子项的父目录不授予父页面、兄弟菜单或接口的访问权。

| 问题 | 合并后的决策 | 原始 ADR |
| --- | --- | --- |
| 菜单由谁发布 | 平台发布版本化清单，客户端使用平台字典 `menu-client` 的稳定编码。0026 的更新取消租户布局覆盖，旧文中的企业覆盖只作历史参考。 | [0026 · 菜单清单](0026-use-versioned-route-menu-manifest.md) |
| 菜单入口放在哪里 | 顶部展示业务菜单，侧栏展示设置菜单。平台通过所属客户端区分二者，分组、名称和排序在菜单管理中维护。0065 取代 0064 的独立归属字段和固定分组。 | [0064 · 业务菜单与设置](0064-separate-business-and-settings-navigation.md) [0065 · 菜单客户端与分组](0065-manage-menu-clients-and-groups.md) |
| 智能体入口放在哪里 | 从顶栏进入「智能体」，左侧菜单按授权展示智能体会话和运行时管理。 | [0074 · 智能体菜单](0074-group-agent-navigation.md) |
| 插件如何增加自定义页面 | 提案中，受信任插件随包交付页面，宿主按当前菜单资格及发布修订自动加载，保留本地路由解析权。 | [0062 · 插件页面随包安装（提案）](0062-install-plugin-pages-with-bundles.md) |
| 何时重新读取 | 登录、上下文变化、窗口重新获得焦点、恢复可见和本地权限失效事件触发读取。0033 取消 0027 授权变更记录中的十秒轮询。丢弃旧上下文的迟到响应。 | [0033 · 刷新时机](0033-refresh-menus-on-context-and-return-events.md) |
| 入口如何确定授权域 | 页面入口固定平台或租户域。角色管理分别使用 `/platform/roles` 和 `/roles`。0042 原列的双域权限管理已由 0043 收窄至 `/platform/permissions`，菜单管理遵循 0026 更新后的平台布局。 | [0042 · 分域入口](0042-separate-platform-and-tenant-management-entries.md) |
| “平台角色管理”放在哪里 | 0045 取代 0044 的前端固定分组。平台菜单配置将“平台角色管理”归入“平台管理”，将接口资源、权限管理和菜单管理归入“访问控制”。 | [0044 · 原目录分组](0044-group-platform-roles-under-access-control.md) [0045 · 平台布局](0045-publish-access-control-menu.md) |

菜单更新只影响导航呈现，服务端授权仍按[权限与数据范围](#权限与数据范围)逐次判定。

## 系统参数与业务字典

**系统参数按键维护当前值，字典按整体快照发布。** 两者都由平台管理，版本和回滚规则分别定义。

| 问题 | 合并后的决策 | 原始 ADR |
| --- | --- | --- |
| 旧配置覆盖如何理解 | 0028、0031 记录了配置租户解析、可见性检查、组织和租户覆盖及独立修订历史。0031 取消固定租户回退。组织、租户、基础值的优先级仅适用于对应历史版本。 | [0028 · 配置范围](0028-enforce-effective-configuration-scopes.md) [0031 · 配置覆盖版本](0031-resolve-configuration-tenants-and-version-overrides.md) |
| 系统参数有几个值 | 0047 移除组织和租户覆盖，保留草稿、发布、回滚和停用。0048 将每企业一值改为平台每键一值，版本历史和投递记录由平台共享。 | [0047 · 单层参数](0047-store-one-value-per-system-parameter.md) [0048 · 平台参数](0048-manage-system-parameters-at-platform-level.md) |
| 字典组如何参与联动 | 字典项保持扁平，同一项可属于多个组。页面把上游选项值映射到下游字典组，映射由页面维护。已发布的项值和组编码保持稳定。 | [0036 · 字典联动](0036-keep-business-dictionaries-flat-for-cascading-selection.md) |
| 发布和回滚切换什么 | 版本包含字典项、全部组、成员和排序。发布同时校验草稿修订与当前生效版本。回滚选择完整历史快照，保留历史版本号并推进生效修订。 | [0027 · 字典快照](0027-versioned-dictionary-public-snapshots.md) [0037 · 整体发布](0037-publish-dictionary-items-and-groups-as-one-version.md) |
| 业务页面读取哪个版本 | 0038 取消无快照时直接读编辑行的例外，统一读取当前生效快照。新选择排除停用项，存量记录仍可显示停用项名称。 | [0038 · 生效快照](0038-evolve-existing-dictionaries-through-effective-snapshots.md) |

**适用版本。** 0038 和 0047 中涉及字典覆盖的描述需结合[业务字典技术规格的 V189 更新](../specs/business-dictionary-spec.md)阅读。V189 起字典编码在全平台唯一，草稿、分组、发布历史和通知共用平台域。旧企业分库与组织覆盖说明适用于 V188 及更早版本。

## 来源与适用范围

- 2026-09-22 整理时，`summer4` 工作树只有 0001–0013。0014–0016 来自 `core` 工作树的未提交记录，整理时对照了 [Issue #69](https://github.com/abluepoint/summer/issues/69)，同步原文和术语，保留来源工作树。
- 身份管理前端合并不改变 AICT IAM、BFF 和连接服务的服务端职责。Summer UI 的公开客户端 PKCE 流程与产品 BFF 的机密客户端及会话要求分别验收。
- 权限模型的历史实施规格见 [Issue #199](https://github.com/abluepoint/summer/issues/199)，实施与验收跟踪见 [Issue #213](https://github.com/abluepoint/summer/issues/213)。Issue 状态不能代替代码和测试证据。
- 新决策按主题归入本页。改变既有决策时另写 ADR，列明替代的具体条款，保留原文、编号和路径。
