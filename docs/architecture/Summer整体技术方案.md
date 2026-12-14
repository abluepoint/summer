# Summer 4 整体技术方案

**基线日期 2026-12-01。** 源码基线为 `main` 工作树，包含 `f06c525fd` 之后尚未提交的本地变更。适用于理解当前架构、接入 Summer 能力和核对部署依赖。 [项目术语](../../CONTEXT.md) · [架构决策索引](../adr/README.md)

## 1. 系统定位与总体架构

Summer 4 为企业应用提供 Spring Boot 基础能力。Summer Sample 将框架能力装配到一个模块化后端，承载客户示例、个人账号、企业组织、平台运营、权限和文件管理等功能。Summer UI 是独立构建的 Web 管理台。浏览器使用同一公开域名访问管理台、业务 API 与授权服务，后端按部署配置连接关系数据库、Redis 和文件存储。 [模块边界](模块边界.md) · [Sample 启动入口](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/SummerSampleApplication.java) · [Sample 运行配置](../../summer-manage-server/src/main/resources/application.yml)

```mermaid
flowchart LR
    Web[用户浏览器] --> Edge[Vite 或 Caddy 同源入口]
    Edge --> UI[Summer UI 管理台]
    Edge --> Sample[Summer Sample 后端]
    App[其他 Spring Boot 应用] -->|引入 Starter| Framework[Summer 4 框架能力]
    Sample --> Framework
    Sample --> SQL[MySQL：业务、授权与任务]
    Sample --> Redis[Redis：会话、缓存与通知]
    Sample --> Files[LOCAL 或 S3 兼容存储]
```

| 部分 | 职责 | 交付方式 |
| --- | --- | --- |
| Summer 4 | 错误及响应契约、MVC 请求处理、JPA 数据访问、资源保护与可选授权服务 | BOM、能力库、自动配置和 Starter |
| Summer Sample | 组织后端业务模块，装配存储、认证、授权与运维能力 | 可执行 Spring Boot JAR |
| Summer UI | 登录、导航、平台及企业管理页面、API 适配 | 独立 Vite 构建产物 `dist/` |

## 2. 框架模块与技术栈

后端使用 Java 21、Gradle Wrapper 9.0.0、Spring Boot 4.0.7、Spring Cloud BOM 2025.1.2 和 Spring Modulith 2.0.7。前端使用 React 17、Arco Design Pro、TypeScript、Vite、React Router 5、Axios 和 `oidc-client-ts`，以 Yarn 1 锁文件固定依赖。 [构建版本目录](../../gradle/libs.versions.toml) · [Gradle Wrapper](../../gradle/wrapper/gradle-wrapper.properties) · [前端依赖](../../summer-ui/package.json) · [Yarn 锁文件](../../summer-ui/yarn.lock)

| 模块系列 | 对应用提供的能力 |
| --- | --- |
| `summer-dependencies` | 提供依赖版本约束，作为 BOM 使用 |
| `summer-common` | `SummerException`、`ReturnCode`、`ErrorCategory`、`ApiResponse` 和消息解析 |
| `summer-mvc` | `@Field`、`@FieldList`、`@FieldContract`、`FieldValues`、具名 Style、requestId、HTTP 日志、响应包装和错误映射 |
| `summer-data-jpa` | 基础实体及 Repository、FreeMarker SQL 模板、`JpaSqlTemplate` 和读取结果投影 |
| `summer-security` | 认证主体访问、安全审计、401/403 响应及安全能力契约 |
| 四个 `*-autoconfigure` | 通过 Spring Boot 条件和 Bean 装配上述能力，允许应用按契约替换实现 |
| 四个单项 Starter、`summer-boot-starter` | 按能力引入依赖，聚合 Starter 组合四个单项 Starter 和 Actuator |

Gradle 共聚合 15 个子项目，其中 `summer-manage-server` 为可执行应用。能力模块提供 API，自动配置拥有默认装配，应用拥有数据库结构、领域规则和生产运行配置。独立的 `summer-ui` 通过 HTTP 消费 API。新业务可按需接入单个 Starter，也可使用聚合 Starter。 [模块定义](../../settings.gradle.kts) · [依赖与发布规则](../../build.gradle.kts) · [Starter 接入指南](../guides/Starter接入指南.md)

## 3. 请求契约与前端集成

1. 入口按路由提供 SPA 或转发到 Spring Boot。Summer MVC 将 requestId 关联到请求、响应和日志。Spring Security 根据入口处理表单登录、会话或 Bearer Token，应用再按当前请求的资源和主体判定访问资格。
2. 声明了字段契约的接口使用具名 Style 验证格式、范围、必填和可空性，并通过 `FieldValues` 读取类型化结果。框架依据字段实际出现的位置判断路径、查询、表单或 JSON 来源。对象数组可用 `@FieldList`。跨字段、权限、存储状态和并发版本由业务层处理。
3. Controller 适配 HTTP，Service 处理领域操作和事务，Repository 处理持久化。复杂列表可通过 `JpaSqlTemplate` 渲染 SQL 并投影到标量、Map、Record、接口等结果类型。Customer 是这条链路的现有示例，公开路由以不可变 `username` 定位客户。
4. 应用 JSON 使用 `code`、`data`、`requestId` 和 `timestamp` 四个顶层字段。`code = 10000` 表示成功，失败详情见 `data.error`，具体编号见[返回码对照表](../guides/return-codes.md)。OAuth/OIDC、二进制内容、文件流和显式 `@RawResponse` 保留原有传输语义。

[参数契约实现](../../summer-mvc/src/main/java/com/abluepoint/summer/mvc/interceptor/FieldValidationInterceptor.java) · [响应结构](../../summer-common/src/main/java/com/abluepoint/summer/common/response/ApiResponse.java) · [Customer 接口](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/customer/CustomerController.java)

Summer UI 在 `src/pages` 组织业务页面，`src/auth` 处理登录、请求恢复和动作权限，`src/menu` 处理菜单清单、授权过滤及层级。失效的登录可以重新走授权，业务写操作由用户确认后再次提交。403 保留当前认证状态，页面可展示后端返回的 requestId。 [路由定义](../../summer-ui/src/routes.ts) · [认证请求适配](../../summer-ui/src/auth/requests.ts) · [认证恢复](../../summer-ui/src/auth/recovery.mjs)

## 4. 登录、会话与接入应用

### 管理台登录

`summer-ui` 是默认公共 OAuth 客户端，使用 Authorization Code + PKCE（S256）与 OIDC。浏览器访问 `/oauth2/authorize`，必要时在同源 `/login` 页面完成认证。登录表单的 `POST /login` 由 Spring Security 处理。授权码回到 `/oauth2/callback` 后，浏览器凭本次 `code_verifier` 换取令牌。ID Token 用于登录身份，访问令牌用于业务 API。两种令牌只保留在浏览器内存，短期授权交易状态可以使用 `sessionStorage`。默认授权码 5 分钟，访问令牌 15 分钟，公共客户端按需重新授权。 [PKCE 决策](../adr/0015-use-spring-security-public-client-pkce-for-summer-ui.md) · [浏览器实现](../../summer-ui/src/auth/oidc.ts) · [默认客户端](../../summer-manage-server/src/main/resources/application.yml)

```mermaid
sequenceDiagram
    actor U as 用户
    participant UI as 浏览器中的 Summer UI
    participant AS as Summer 授权服务
    participant API as Summer 业务 API
    U->>UI: 打开管理台
    UI->>AS: 发起授权并发送 PKCE challenge
    opt 需要建立登录会话
        U->>AS: 提交同源表单与 CSRF token
    end
    AS-->>UI: 回调授权码
    UI->>AS: 用授权码和 verifier 换令牌
    AS-->>UI: 访问令牌与 ID Token
    UI->>API: 携带 Bearer Token
    API-->>UI: 返回授权后的业务结果
```

Servlet 登录上下文、CSRF 和保存的跳转请求由 Spring Session 管理，默认空闲期 30 分钟。Redis 会话索引用于会话展示、活动检查和撤销。Cookie 写请求遵守 CSRF 校验，携带 Bearer 的请求独立验 JWT。Servlet 会话和已签发访问令牌各有自己的生命周期。 [共享会话决策](../adr/0029-share-servlet-login-context-and-isolate-bearer-authentication.md) · [会话索引](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/identity/SessionIndexService.java)

### 接入应用与 OAuth 注册

| 场景 | 注册及签发流程 | 调用主体 |
| --- | --- | --- |
| 浏览器管理台 | 管理台「OAuth 客户端」创建公共客户端，登记回调 URI 与 scope。授权码流程强制 PKCE | 登录用户 |
| 服务间调用 | Summer Security 支持显式配置机密客户端。后台服务保管凭据，用 `client_credentials` 取得令牌 | 服务应用，目标接口按自身授权规则判断 |
| 企业接入应用登记 | Sample 的 `Application` 管理应用资料、协议配置及凭据生命周期，目前使用进程内记录 | 为应用建立管理记录。OAuth 签发服务从其客户端仓库加载实际注册 |

浏览器与后台服务的选择取决于本次调用代表的主体。带后端的 Web 应用在代表用户调用时同样可以使用授权码 + PKCE，由后端接收回调和换令牌。当前 Sample 默认注册的是 `summer-ui` 公共客户端。 [公共客户端管理](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/OAuthClientManagementController.java) · [服务端客户端装配](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/JdbcOAuthStorageConfiguration.java) · [应用登记实现](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/application/ApplicationService.java)

### 应用接入首版改造方案

首版将「OAuth 客户端」菜单改为「应用管理 → 应用列表」，沿用现有菜单标识和 `/oauth-clients` 地址。平台管理员在这一个入口查看内置客户端、为企业登记外部应用、管理客户端状态及授权同意。查看、登记、修改、停用和轮换凭据分别在服务端校验操作资格和目标应用归属，沿用平台管理权限边界。`summer-ui` 在页面上作为内置客户端只读展示，服务端对其注册、配置和状态提供同样的保护。其 `client_id`、issuer、登录和退出回调、scope、浏览器 PKCE 及会话流程沿用当前配置。 [现有菜单路由](../../summer-ui/src/routes.ts) · [管理台登录决策](../adr/0015-use-spring-security-public-client-pkce-for-summer-ui.md)

#### 应用档案与客户端注册

「创建应用」独立保存应用 ID、名称、描述、所属企业、负责人和可选图标。新建档案显示「未配置」，可以先完善资料，再从列表点击「配置接入」登记 OAuth。应用资料使用自己的版本号。OAuth 客户端持有自身唯一的 `client_id`、授权方式、scope、状态和版本，应用档案通过注册记录的内部 ID 关联它。首版每份档案最多关联一个客户端，同一套 ERP 需要网页登录和后台同步时，可以分别登记两条接入。 [应用资料迁移](../../summer-manage-server/src/main/resources/db/migration/mysql/V217__separate_application_profiles.sql) · [OAuth 持久化结构](../../summer-manage-server/src/main/resources/db/migration/mysql/V24__oauth2_persistent_storage.sql)

| 接入类型 | 独立注册配置 | API 调用身份 |
| --- | --- | --- |
| 用户登录 | 公共客户端，`authorization_code` + PKCE S256，登记精确回调地址和允许的 scope | 登录用户，受用户在目标域的现行权限限制 |
| 服务间调用 | 机密客户端，`client_credentials`，服务端使用 `client_secret_basic` 认证，配置允许的业务 scope | 应用自身，按绑定的企业范围和显式授予的服务接口权限访问 |

服务端按接入类型固定授权方式和客户端认证方式。服务端生成机密客户端凭据，只在创建或轮换成功时显示一次，OAuth 仓库保存密码编码后的值。列表、详情和审计只记录客户端标识、变更、操作者及 requestId 等必要信息。服务端按注册关系确定服务客户端的企业归属，验证目标域、业务接口授权及 scope。 [服务端客户端装配](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/JdbcOAuthStorageConfiguration.java) · [业务接口授权](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/application/permission/BusinessResourceAuthorization.java)

#### 持久化与升级顺序

1. **后端与迁移。** V216 建立应用档案与客户端关联，V217 允许先保存独立档案。配置接入时，在同一事务写入 OAuth 注册和档案关联。通过原登记接口提交应用及接入资料的旧请求继续支持原来的事务。沿用客户端仓库的 `client_id` 唯一性和版本检查，停用以客户端状态为准并阻止新授权与令牌签发。已签发令牌沿用现行过期及撤销规则。应用创建及资料编辑接口承接原登记及修改接口各自的有效权限绑定。
2. **兼容已有客户端。** 保留现有客户端的内部记录 ID、`client_id`、状态、回调地址、scope 和授权同意。归属明确且经核对的外部客户端直接关联其原注册记录。归属待确认的客户端继续由平台管理，待确认后补齐档案。`summer-ui` 沿用原有配置装配和注册记录。
3. **管理台与发布。** 后端上线并回读既有注册后，通过统一菜单清单发布「应用管理 → 应用列表」名称和页面。新旧书签进入同一地址。页面按接入类型展示回调配置或凭据管理操作，并继续提供已有授权同意的查看和撤销。 [客户端持久化实现](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/JdbcSummerOAuthClientStore.java) · [菜单清单接口](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/menu/MenuManifestController.java)

#### 首版验收条件

- 仅填写应用资料即可创建，刷新后仍为「未配置」。从该档案独立保存接入配置后，以同一应用 ID 回读。编辑资料时核对 OAuth 客户端标识、回调和作用域。
- 从现有管理台依次验证 `summer-ui` 登录、刷新后重新授权、退出和再次登录。内置客户端在「应用管理 → 应用列表」可查看，直接调用管理 API 修改或停用时予以拒绝。
- 通过真实授权端点完成公共客户端的 PKCE 换码，错误回调地址或 verifier 被拒绝。机密客户端用 `client_credentials` 访问一个显式授权的只读业务接口。错误凭据、未授权接口及跨企业调用均被拒绝。
- 停用后验证该客户端无法取得新令牌，另一客户端继续运行。机密客户端轮换后验证旧凭据失效、新凭据可用。应用及客户端在重启后可回读。重复标识、事务失败和旧版本更新均有明确拒绝结果，应用档案与客户端注册保持一致。
- 从既有库升级，核对客户端标识、归属、状态、回调、scope、授权同意及原菜单授权。页面与直接请求均验证无权限账号和不同企业的数据边界。

## 5. 企业边界与授权模型

个人账号是登录主体。企业使用稳定的 `enterpriseId` 划定租户，账号通过成员关系加入企业。企业成员的直接角色与企业用户组继承的角色合并生效，部门负责组织归属及数据范围。平台管理员资格、平台角色和企业成员关系分别维护。平台可维护企业登记、状态和权限定义，企业在本域内维护成员、部门、用户组和角色授权。 [统一术语](../../CONTEXT.md) · [企业成员决策](../adr/0032-persist-enterprise-members-and-organization-context.md) · [平台权限目录](../adr/0043-platform-only-permission-management.md)

| 判定层 | 判定依据 | 示例 |
| --- | --- | --- |
| 认证和域 | 认证主体、平台或目标企业、当前有效成员关系 | 员工可能在两个企业拥有不同角色 |
| 菜单资格 | 发布后的菜单清单、所属客户端、菜单绑定权限 | 可见菜单由当前身份取得，目录负责组织下级入口 |
| 接口资格 | 实际 MVC 方法和规范化路由、接口资源、权限绑定及适用的 OAuth scope | 查看订单与审核订单可分别授权 |
| 数据范围 | 对已接入行级过滤的操作，在权限和租户范围内计算本人或组织范围 | 有查询权限的员工可只看到本人负责的记录 |

角色可分别取得业务权限和数据范围。一项业务权限可同时绑定菜单与接口，授权系统按所访问的资源独立判断。平台统一维护权限和接口资源目录，租户角色从目录选用。未获授的受管接口默认拒绝。当前激活的企业用于前端导航和请求上下文，服务端按目标域和有效资格执行检查。读取与撤销本人会话、维护本人资料等入口使用专门的主体边界。 [资源绑定决策](../adr/0046-bind-resources-to-business-permissions.md) · [接口鉴权入口](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/AuthorizationRequestInterceptor.java) · [行级范围](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/BusinessDataScopes.java)

## 6. 管理台和业务能力

| 领域 | 当前能力 | 入口或依据 |
| --- | --- | --- |
| 个人中心与平台用户 | 本人资料、头像、安全手机和邮箱、改密、会话管理和实名认证提交。平台用户管理可维护受权资料、审核身份证人像面与国徽面。审核使用材料版本，当前审核人不能审核自己的申请 | [个人中心接口](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/identity/PersonalProfileController.java) · [平台用户接口](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/identity/PlatformUserController.java) |
| 平台及企业管理 | 平台管理企业、管理员、部门、用户组与角色。企业管理本企业资料、成员、组织、用户组与角色。成员加入、停用和移出按对应企业处理 | [平台和租户入口决策](../adr/0042-separate-platform-and-tenant-management-entries.md) · [模型术语](../../CONTEXT.md) |
| 权限和菜单 | 接口目录扫描与历史、权限组、业务权限、菜单及接口绑定、数据范围、菜单清单发布和当前可见菜单 | [权限管理规格](../specs/permission-management-spec.md) · [菜单清单接口](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/menu/MenuManifestController.java) |
| 业务字典与系统参数 | 字典项、字典组、联动、草稿及发布版本。系统参数支持版本发布和回滚，配置读取按平台或企业解析有效值 | [字典设计](../specs/business-dictionary-design.md) · [参数发布](../guides/summer4-system-parameter-release-118.md) · [配置域决策](../adr/0031-resolve-configuration-tenants-and-version-overrides.md) |
| 文件管理 | 登记本地或 S3 存储库、目录浏览、分片续传、下载和删除。头像与实名材料使用独立存储位置策略，实名附件额外检查实名材料读取权限，文件管理器以只读方式提供 | [文件设计](../specs/platform-file-management-design.md) · [存储策略接口](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/api/permission/FileStoragePolicyController.java) · [文件接口](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/api/permission/PlatformFileController.java) |
| 运行支撑 | 任务调度、进度、实时消息、审计、密钥管理、受信插件、统计、诊断和发布检查 | [管理台路由](../../summer-ui/src/routes.ts) · [能力验收记录](../guides/summer4-t36-final-acceptance.md) |

## 7. 数据、事件与运行支撑

| 组件 | 数据和一致性职责 |
| --- | --- |
| MySQL 与 Flyway | 保存持久业务数据、OAuth 客户端、授权和同意记录、审计及任务数据。Sample 默认使用 `db/migration/mysql`，关闭 Hibernate 自动建表，执行迁移校验。仓库当前迁移到 V215，V207 至 V215 涵盖业务权限标记、企业用户组、个人资料与安全设置、实名申请及审核 |
| Redis 与 Caffeine | Redis 保存 Servlet 会话及索引，并参与缓存和通知。支持版本化的两级缓存使用 Caffeine 作为节点内缓存、Redis 作为共享层，版本变更让节点读取新数据 |
| Outbox | 对接入发布机制的变更，将状态与待投递事件保存在同一事务。字典、系统参数和授权变更通过各自消费者刷新有关状态。授权事件管理页面已退役，内部投递和权限缓存失效仍由服务处理 |
| Quartz 与实时订阅 | Quartz 使用 JDBC 作业存储和集群配置。运行记录保存任务状态与进度，实时消息通过 WebSocket 交付。启用对应配置时，Redis Pub/Sub 支持跨节点消息转发 |
| LOCAL 与 S3 | 数据库保存库登记、策略和部分条目元数据，文件字节由本地目录或对象存储负责。断点续传使用服务端暂存及完成回执，多实例部署需要共享续传目录和有效的文件锁。数据库提交与物理文件写入分别完成，两者出现差异时按登记、元数据和实际对象核对 |

[持久化配置](../../summer-manage-server/src/main/resources/application.yml) · [V215 迁移](../../summer-manage-server/src/main/resources/db/migration/mysql/V215__personal_identity_review.sql) · [两级缓存](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/cache/VersionedTwoLevelCache.java) · [授权事件决策](../adr/0041-retire-authorization-event-management.md) · [实时转发](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/realtime/RealtimeMessageNodeRelay.java) · [文件一致性](../specs/platform-file-management-design.md#4-文件操作与一致性)

签名密钥随部署选择存储实现。Sample 提供 MySQL 密钥存储和自动轮换调度，也提供引用、环境和文件装配。任务由注册的受信处理器执行，保存执行、尝试和进度。需要保护的读取可通过受控的超时、重试、限流、隔舱和熔断运行。 [密钥装配](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/key/KeyCapabilityConfiguration.java) · [任务调度](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/task/TaskSchedulerService.java) · [读取保护](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/resilience/ResilientReadService.java)

## 8. 部署与运维

### 本地开发

后端可用 `./gradlew :summer-manage-server:bootRun`，前端从 `summer-ui` 执行 `yarn install --frozen-lockfile` 和 `yarn dev`。后端连接由环境提供的数据库和 Redis。浏览器可见的 origin、Sample issuer、登录页面地址、回调及退出回调必须匹配实际入口。Vite 负责代理 API 和协议请求。 [项目启动说明](../../README.md) · [前端启动说明](../../summer-ui/README.md) · [Vite 配置](../../summer-ui/vite.config.ts)

2026-12-01 对本机开发实例的只读核对显示，管理台实际入口为 `127.0.0.1:5174`，登录页和 OIDC discovery 均返回 200，issuer 同为 `http://127.0.0.1:5174`，discovery 宣告 S256。Sample 监听 `127.0.0.1:8080`，Actuator 报告 `UP`。Docker Desktop 的 `local-base-k8s` 中 MySQL、Redis、RustFS Pod 处于 Running，宿主机回环 RustFS 转发的 `/health` 返回 200。上述检查确认入口、公开协议元数据和健康状态。

### 同源部署

1. 以 `./gradlew :summer-manage-server:bootJar` 生成 `summer-manage-server.jar`，用 `yarn build` 生成 `summer-ui/dist`。Caddy 的站点配置使用 `SUMMER_PUBLIC_HOST`、`SUMMER_UI_DIST` 和 `SUMMER_BACKEND_ORIGIN` 定位公开入口、静态资产和后端。
2. Caddy 将 `/oauth2/callback` 交给 SPA，将 `POST /login`、业务请求和协议流量交给 Spring Boot。对外使用公开 HTTPS origin 配置 issuer 和回调，核对业务、实时和内部接口的访问策略。示例 Caddy 会转发 `/internal`，其可达性由实际部署拓扑和访问控制配置决定。
3. 由运行环境提供数据库、Redis、签名密钥和存储凭据。S3 库可按库保存加密凭据，主密钥由服务端配置供运行时解密。多节点共同使用会话、业务库和配套存储时，核对 Session 命名空间、Quartz 实例、缓存版本和文件暂存卷的一致性。
4. 运维通过 Actuator `health`、`info`、`metrics`、`prometheus` 以及 Sample 的运行诊断查看状态。请求日志用 requestId 关联错误和审计，链路追踪通过 Micrometer/OpenTelemetry 接入。实例、监控端点和凭据的访问由部署配置控制。

[Caddy 配置](../../summer-ui/deploy/Caddyfile) · [部署指南](../guides/summer4-deployment-93.md) · [运行依赖](../../summer-manage-server/build.gradle.kts) · [存储凭据设计](../specs/platform-file-management-design.md)

## 9. 交付与验证

| 验证层 | 仓库中的入口 | 主要验收内容 |
| --- | --- | --- |
| 构建和边界 | `./gradlew check`、`verifyModuleBoundaries`、Modulith 测试 | 依赖白名单、无模块环、模块公开接口、框架与 Sample 的职责边界 |
| 后端行为 | JUnit、MockMvc、Testcontainers 与定向验收脚本 | 请求契约、真实 Security 过滤链、持久化、允许与拒绝、企业隔离、会话与升级迁移 |
| 前端质量和分流 | `yarn typecheck`、`yarn lint`、`yarn test`、`yarn build`、`yarn test:proxy:production` | 类型、界面行为、构建产物、同源路由、静态回调与代理边界 |
| 业务端到端 | `yarn test:e2e:auth`、`yarn test:e2e:management-domains` 及功能专项脚本 | 登录和重登、角色与菜单、请求结果、数据范围、真实浏览器和实际服务链路 |
| 数据升级 | Flyway 校验、备份隔离还原及升级前后对照 | 新库与升级库、已有关系和数据、授权保留与撤销结果、升级后回读 |

发布验收需要绑定到实际制品和目标环境。权限变更同时覆盖可见菜单、可调用接口和可访问记录，迁移验收覆盖历史授权与业务引用。本方案的环境核对范围为上一节所列的只读入口和健康状态。 [根构建](../../build.gradle.kts) · [Modulith 测试](../../summer-manage-server/src/test/java/com/abluepoint/summer/sample/ModulithArchitectureTest.java) · [前端脚本](../../summer-ui/package.json) · [升级验收](../guides/summer4-t36-upgrade-acceptance.md)

## 10. AICT 接入能力的当前实现

Sample 已含应用登记、Agent、连接服务目录及绑定、委托、MCP 执行许可、调用入口和审计等后端组件。应用、Agent、连接绑定和执行许可等服务目前使用进程内记录，物理调用通过 `ConnectionServicePort` 接入，当前装配提供 `InMemoryConnectionServicePort`。这些实现可用于验证管理和授权流程。 [应用登记](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/application/ApplicationService.java) · [连接端口](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/connection/ConnectionServicePort.java) · [内存连接实现](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/connection/InMemoryConnectionServicePort.java)

`bff-runtime` 是可选 Spring Profile。它提供 BFF 会话及 CSRF 边界的装配，当前 state 和 Product Session 是内存实现，默认 OIDC 换码器和 MCP 客户端返回未配置状态。独立连接服务、持久凭据托管及端到端 BFF 集成属于 AICT 专项方案中的交付内容。当前 Summer UI 的运营和管理入口由第 4 节的浏览器 PKCE 链路支撑。 [BFF 装配](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/bff/BffRuntimeConfiguration.java) · [身份前端归属](../adr/0023-consolidate-identity-frontend-in-summer-ui.md) · [AICT 技术设计](../specs/aict-unified-identity-technical-design.md)
