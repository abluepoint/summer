# Summer 插件扩展点验收记录

2026-12-31 更新。本机开发工作树。范围依据[推进计划](../../specs/plugin-extension-roadmap.md)，开发入口见[接入指南](../../guides/summer-plugin.md)。

**第三轮最新验收**　[2.1.0 明细缓存、私有附件与配置访问](p2.md)包含真实 Web、独立 MySQL、故障模拟及回收边界。[真实请求编号](p2-web.json)已去敏。

> 目前安装方式和后端契约见[上传安装复验](spring-upload.md)及 [ADR 0071](../../adr/0071-install-spring-mvc-plugins-from-upload.md)。以下保留调整前的阶段性证据。早期的预登记审核、原始服务和在线切换流程已经撤下。

## 上一轮复验

[逐模块结果与制品摘要](verification.json)对应本机源码 `7823b2104`。Gradle `check` 和 `pluginBootCheck` 均通过。以下统计按测试报告汇总，单独复测的项目只计算一次。

| 执行范围 | 结果 |
| --- | --- |
| 后端 14 个有测试报告的模块 | 1,506 项中 1,467 项通过，0 失败，39 项按环境条件跳过。上轮失败的 11 项全部通过 |
| 另行运行的本机 MySQL 测试 | 39 项中补跑配置、组织、成员和任务幂等 24 项，全部通过。复测使用的 7 个临时库均已核实移除 |
| 合并后 | 1,491 项通过，0 失败，15 项未执行。权限迁移协议的 12 项依赖外部提供的数据库、独立账号和 Redis 资源租约，项目文件的 3 项依赖额外共享存储容器环境 |
| 前端 | 类型检查、完整测试和生产构建通过。插件页面和管理组件共 27 项，导航与管理回放另 109 项 |
| 管理入口 | 本机服务健康为 `UP`。重启前后 408 个会话无缺失。再次预览未获批的 2.0.0 时，页面显示 `owner_id`、`department_id` 和幂等要求，安装仍被拒绝。无新增授权或测试绑定 |

前面的实现提交与下文分阶段证据分别保留。该轮真实 Web 业务写入限于当时获批的 1.0.0。打包自检和静态预览不构成新版制品审批。

## D1–D3　浏览器、真实令牌与 MySQL

**授权范围**　仅在本机临时创建两套企业租户、一个同时加入这两个租户的普通成员、一个专用公开客户端。仅本次测试批准 `plugin-data` 1.0.0，主包 SHA-256 为 `848a439988fdc8c829390f1a85dc5d64ea303417f2ad1e2aa1a867f63940ed82`。原审核文件逐字节保留。临时启动参数指向追加该条目的副本。无远端部署和发布。

**入口**　真实 Chrome 登录，管理账号从「设置 → 插件管理 → 数据源管理」保存绑定和测试连接，从「插件列表」上传、核对包回显、安装和启用。使用管理接口分别绑定菜单、列表、三个写接口，创建两个临时租户各自的角色。授权操作由具备平台及这两个测试租户管理权限的账号完成。成员从个人菜单切换租户，点击业务菜单「插件资产台账」。新增、改名、删除由页面触发。另用同一浏览器内存令牌发起直连请求核对无菜单访问、旧版本和旧修订。全部业务请求使用服务端真实授权，未拦截 HTTP 响应。

**委托**　专用客户端使用本机回调地址和授权码 PKCE。只读会话申请 `openid profile enterprise.plugins.read`，读写会话仅加 `enterprise.plugins.write`。仅在验收时用本机开发入口选择客户端。专用令牌不含控制台租户选择提示，选择器通过同一登录会话的 `GET /api/v1/session` 读取成员列表，校验主体一致后仅用于展示。没有修改令牌或代入平台权限。已恢复这两处测试接线。日常 `summer-ui` 客户端仍只有插件读取范围，不能据此承诺默认登录即有写权限。

[脱敏请求和 MySQL 回读](web-mysql.json)保留 167 个请求编号。表内的键可在文件的 `TABLE_PREFIX` 和 `SCHEMA` 两段分别查找。HTTP 200 的业务成功码为 10000，403 为 20001，原始 JS 模块不含业务码。

| 场景 | 前缀表 | 独立 Schema | 证据键 |
| --- | --- | --- | --- |
| 仅菜单 | 模块 200，列表 403 | 同左 | `menu-only-module`、`menu-only-no-list` |
| 仅列表 | 导航无页面，模块 403，列表 200 | 同左 | `list-only-no-menu`、`list-only-module-denied`、`list-only-direct` |
| 只读角色带写范围 | 三种写操作均 403 | 同左 | `read-role-*` |
| 写角色带只读令牌 | 三种写操作均 403，页面标出缺失范围，表空 | 同左 | `write-role-read-token-*`、`mysql-readback` |
| 授权写入 | 新增版本 1，改名到 2，版本 1 改名、删除均返回 changed=false，版本 2 删除成功 | 同左 | `create-A`、`rename-A`、`optimistic-lock`、`delete-A` |
| 同一业务 ID | A2/B1 → A2/B2 → 仅 A2 → 空 | 同左 | `mysql-readback`、`delete-B`、`still-A-after-B-delete` |
| 原页面撤权 | 相同令牌提交改名、删除均 403，仍为 A2/B1 | 同左 | `same-page-revoke-rename`、`same-token-after-revoke` |
| 停用、重启用 | 2 → 3 → 4 | 6 → 7 → 8 | `disabled-old-*`、`reenabled-stale-*` 均 403。新修订 A 写仍拒绝，B 写成功 |

台账由服务端生成 UUID，无法从表单指定相同 ID。每种模式只在 B 租户的临时表用参数受限的 SQL 测试夹具补一条与 A 同 ID 的记录。其余增删改查经过 Web。两个模式使用相同的主数据源 Bean，各自分配独立临时名称，切换时先停用并核对两处都为空。

### 回收与核对

- 移除两份成员角色关系、测试角色和成员关系，解除资源关联并删除三项临时权限和权限组。两个测试企业按平台流程归档为 `DELETED`，测试用户停用。平台自动生成的个人租户和归档企业的初始权限记录仅在这三个失效域保留。
- 停用、卸载台账，释放绑定。保留平台卸载修订 10、已解除绑定修订 5、发布记录及审计。回收临时上传文件。单独核对测试库名、命名空间所有者、表清单及业务行数为零后，清除临时前缀表和测试 Schema。平台卸载流程不会删表。
- 从专用客户端撤销插件范围并停用，核对无应用连接和第三方授权，定向移除该客户端及其 20 条测试授权。撤销测试会话、清除本轮设备记录和本机测试口令。没有放宽原有客户端。
- 备份并验证本地数据和 12 个仅驻内存的会话。按原启动器恢复服务，407 个会话无缺失。重新登录读回原审核清单的两个版本，仅 `management-check` 2.0.0 启用，修订 20，有效绑定为零。逐行摘要比对原有 2 个客户端、4 个账号、11 个租户、16 份成员关系、198 个权限、669 项资源关联、角色授权、2 项插件状态和 105 个当前菜单项，无原行缺失或内容变化。新增初始化权限、授权及角色关联数与三个临时域内记录数逐项一致。

## D4–D10　自动化证据

首轮定向 Gradle 回归共 74 项通过，包括模块边界、插件运行时、Spring 适配、自动装配、管理服务和配置授权回归。Boot JAR 启动检查通过。前端 TypeScript 检查、插件契约、页面回放（含父测试共 8 项）、管理组件 16 项全部通过。

- 运行时以真实 Felix 装配。版本化注册表针对重复键、同点重复 ID、未知主版本、失败逆序释放和重复关闭做回归。独立构建原始 SPI、Spring 问候、资产台账 1.0.0 及 1.1.0。原 1.0.0 的主包摘要保持不变。
- [配置版 HTTP 测试](../../../summer-manage-server/src/test/java/com/abluepoint/summer/sample/plugin/PluginConfigurationHttpTest.java)使用模拟 JWT、真实 Spring MVC 处理器、持久化授权和隔离的 H2。发布后分类 1 → 2、长度 12 → 5，草稿阶段仍为 1 和 12，回退后恢复。校验失效分类、超长名称、切换租户、撤销原配置接口、数据范围、插件操作及停用。独立 SPI 测试确认跨请求句柄和未声明键失效。参数读取以宿主正向清单为限。
- Chrome 组件回放使用模拟 HTTP，检查分类选择、长度变化、撤权清空、缺失写范围提示、包回显与数据源绑定。与上方真实令牌证据分开计数。
- 1.1.0 及后续版本均未加入本机审核清单。未给真实成员加平台字典或系统参数授权。普通成员缺少原配置接口、数据范围或委托时应拒绝，详见[授权条件](../../guides/summer-plugin.md#已发布配置)。

## P1 第二轮　结构、范围、回执与审计

| 方法 | 已验证的行为 | 边界 |
| --- | --- | --- |
| [结构测试](../../../summer-plugin-spring/src/test/java/com/abluepoint/summer/plugin/spring/PluginSchemaTest.java) | 两种存储位置均能只读预检。建列中断后只补空值，保留已填内容。拒绝无归属、改主键或旧列、不相同的运行与建表目标。两租户同 ID 分别解析负责人，变更映射后原计划失效 | H2 与宿主测试映射 |
| 原预检接口测试（`2ca89448c` 中的 `PluginSchemaHttpTest.java`） | 单独授权预检。缺摘要、旧绑定修订、撤销预检资格、插件启用期间均拒绝执行。升级后回退保留已填列 | 测试专用 1.2.0 JAR，仅在隔离的测试进程生成 |
| [范围版接口测试](../../../summer-manage-server/src/test/java/com/abluepoint/summer/sample/plugin/PluginScopedHttpTest.java) | 本人、本部门、本部门及下级、指定部门的范围分别得到 1、2、4、1 条。每页 1 条。未授权为 0，范围外修改、删除不命中。绑定写入主体和任职。重试返回同 ID，冲突、撤销和丢失确认分别验证 | 模拟 JWT 和预置的租户 DATA 关联。共用数据源、管理与业务分库的 H2 各跑一次 |
| [事务与投递测试](../../../summer-plugin-spring/src/test/java/com/abluepoint/summer/plugin/spring/internal/data/BusinessJournalTest.java) | 两个并发同键请求只执行一次。回滚后资产和回执都为零，接收端提交后断连时待投递事件可用同一 ID 重投 | 独立 JDBC 事务验证，不声称跨库同时提交 |
| [原生 MySQL 检查](../../../summer-manage-server/src/test/java/com/abluepoint/summer/verification/PluginMySqlCheck.java) | 两种模式都完成非空表升级、同 ID 跨租户归属、区分大小写、范围分页、幂等、回滚、审计投递和回退兼容。核对并删除当次新建的两个测试库 | 本机既有 MySQL 9.7.1，读取声明，使用测试策略和配置值。未执行新包代码或更改平台业务库 |
| 独立打包和 Chrome 组件 | 原始 SPI、Spring、台账 1.0.0、1.1.0、2.0.0 全部自检成功。2.0.0 还模拟提交前配置变化并核对事务回滚。页面回放 9 项和管理组件 18 项通过，覆盖网络中断手动重试、版本切换时旧回调、审计重投 | 页面模拟 HTTP。真实 Web 证据仅对应 1.0.0 |

### 恢复审核清单后的真实管理入口

本机启动器加载提交 `68771873c`。Chrome 用实际控制台令牌进入「插件管理」的两个独立菜单。审核列表仍仅有原有两项，数据源为空。上传以下包只做静态预览，均显示未审核、未绑定，安装按钮不可用。取消后无新登记、无绑定、上传目录无文件。预检和审计重投两个新增接口登记成功，原管理账号没有自动获得权限。重新核对已有接口身份、授权、菜单、外键和 407 个会话，均无缺失。

| 本机静态预览 | 请求编号 | HTTP / 业务码 | 回显 |
| --- | --- | --- | --- |
| 1.0.0 | `d707bd43-584f-498a-8611-5af8db4b617d` | 200 / 10000 | 4 个接口，0 项配置读取 |
| 2.0.0 | `94980878-a43c-4962-b65e-67f5aee9a80b` | 200 / 10000 | 5 个接口，3 项配置读取。390 像素视口中弹窗内容宽度和滚动宽度均为 366 像素 |

以上只证明包静态回显与未审批拒绝。2.0.0 的业务行为由隔离测试验证，未在本机实际租户启用。

### 配套回归

- 真实 MySQL 配置与授权附加矩阵覆盖 6 个独立临时库、21 项用例，全部通过。旧数据先迁到 V240，再用独立历史表建立 1.0.1 基线并迁到 1.0.43。核对平台字典与参数、组织、成员资格、旧令牌和跨租户拒绝。测试先关闭 Spring 上下文，再逐库确认删除，未改动开发业务库。
- PostgreSQL 的 Hibernate 建表测试核验插件、字典和邮件模板的大文本映射以及 `summer_sample_customer` 的种子和唯一约束，3 项通过。实际管理库继续使用已有 MySQL Flyway 迁移。
- 导航客户端拆分后，默认「运行时管理」属于设置根层，「智能体」属于业务根层。企业用户组接口 6 项复测通过。Chrome 路由、菜单编辑、资源导航和分域管理组件合计 109 项通过，均为合成接口回放。

### 本机构建复查

```sh
./gradlew check :summer-manage-server:pluginBootCheck
# 旧服务示例和预检测试的复验命令仅适用于提交 2ca89448c。
./gradlew -p docs/guides/examples/hello-summer verifyPlugin
./gradlew -p docs/guides/examples/hello-spring verifyPlugin
./gradlew -p docs/guides/examples/plugin-data verifyPlugin
./gradlew -p docs/guides/examples/plugin-data verifyPlugin -Pvariant=configured
./gradlew -p docs/guides/examples/plugin-data verifyPlugin -Pvariant=scoped
cd summer-ui
yarn typecheck && yarn test && yarn build
node scripts/verify-plugin-pages.mjs
SUMMER_PLUGIN_RACE_EVIDENCE_DIR="$(mktemp -d)" node scripts/verify-plugins-race-component.mjs
```

服务端完整回归需要测试用 Redis 用户、口令和独立逻辑库，按现有测试约定注入进程。可选的 `:summer-manage-server:pluginMySqlCheck` 只连接本机 3306。通过 `SUMMER_PLUGIN_MYSQL_USER` 指定测试用户，从标准输入读取口令。测试账号需有创建和移除本次临时库的权限。脚本不启动其他管理服务。
