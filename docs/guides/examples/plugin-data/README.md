# 插件数据源与资产台账

`plugin-data` 是一个租户级 Spring MVC 插件。开发者在 [AssetRepository](src/main/java/example/inventory/AssetRepository.java) 中注入标准 `javax.sql.DataSource` 和 Spring `JdbcTemplate`，SQL 里只使用逻辑表名 `asset`。同一个 JAR 可用于两种隔离方式。

| 数据源管理中的选择 | 逻辑表 | 物理位置 |
| --- | --- | --- |
| 应用表前缀 `ledger_` | `asset` | 宿主所选库的 `ledger_asset` |
| 独立 Schema `ledger_app` | `asset` | `ledger_app.asset`，在 MySQL 中使用独立数据库 |

## 1. 构建和自检

在 Summer 根目录使用 JDK 21。示例从管理服务 Boot JAR 提取编译契约，H2 只用于独立自检。首次构建需能解析 H2 2.4.240。

```sh
./gradlew :summer-manage-server:bootJar
./gradlew -p docs/guides/examples/plugin-data verifyPlugin
```

如果已解压独立源码包，在工程目录按实际位置设置 `SUMMER_HOME` 后执行以下命令。

```sh
"$SUMMER_HOME/gradlew" -p . verifyPlugin \
  -PhostJar="$SUMMER_HOME/summer-manage-server/build/libs/summer-manage-server.jar"
```

自检在同一个 H2 内存库依次装配两种模式，验证新增、列表、版本冲突、跨租户拒绝、停用重载和删除。成功后输出待上传的 JAR 路径、文件摘要与发布摘要。

## 2. 声明与调用

[源清单](src/main/summer-plugin.json) 的 `summer.data.resource@1` 中每个元素描述一张逻辑表。通过 `read` 和 `write` 分别授权本插件的操作 ID。省略某一项即不给相应能力。GET 不能列入写入操作。不得在包中加入 schema、表前缀、连接信息或任意 DDL。

```json
{
  "id": "asset",
  "primaryKey": "id",
  "columns": [
    { "name": "id", "type": "VARCHAR(64)" },
    { "name": "name", "type": "VARCHAR(120)" },
    { "name": "version", "type": "BIGINT" }
  ],
  "read": ["list", "create", "rename"],
  "write": ["create", "rename", "remove"]
}
```

- 表和字段名用小写字母开头，可包含小写字母、数字和下划线，最长 48 字符。前缀加表名最长 63 字符。一个插件最多声明 64 张表，每张最多 64 个业务字段。
- 支持 `BIGINT`、`INTEGER`、`BOOLEAN`、`DATE`、`TIMESTAMP`、`TEXT`、`VARCHAR(1…999)` 和 `DECIMAL(p,s)`。精度 1～38，小数位 0～9 且不超过精度。默认非空，可设置 `nullable: true`。主键使用一个非空且非 TEXT 的业务字段，由应用赋值。
- 租户表由宿主补充非空 `tenant_id`，主键为 `(tenant_id, id)`。平台表仅用业务主键。应用不能在请求字段、DDL 或 SQL 中指定租户列。查询、计数、更新和删除自动限制到当前租户，`SELECT *` 只展开已声明的业务列。
- 容器按类型提供 `dataSource`、`jdbcTemplate`、`namedParameterJdbcTemplate` 和 `jdbcClient`。在 `@Transactional` 方法中，直接取出的 JDBC 连接和 Spring JDBC 使用同一个物理事务。请用 try-with-resources 及时归还连接，检查异常需要回滚时按 Spring 约定配置 `rollbackFor`。
- 在请求期间使用连接。初始化、异步线程及调用结束后不能借用或继续操作连接。禁止自行提交或切换数据库，不能通过解包取得底层连接池。事务提交前复核本地插件修订状态。

支持参数化的单表 SELECT、INSERT、UPDATE、DELETE。可用列投影、COUNT、MIN、MAX、AVG、SUM、AND、OR、括号、IN、LIKE、IS NULL、ORDER BY、LIMIT 和 OFFSET。用占位符绑定字符串和业务值。批量写入使用 PreparedStatement 批处理。不支持任意 SQL、跨表 JOIN、子查询、存储过程、DDL、多语句、手工限定物理表名或自动 JPA 映射。

## 3. 在数据源管理中绑定插件

1. 登录 Summer，在「设置 → 平台与系统 → 插件管理」展开目录，进入「数据源管理」，点击「新增绑定」。
2. 选择或输入插件 ID `plugin-data`，从「运行数据源」选择已注册的 Spring 数据源。独立数据源账号由宿主连接池管理，页面不保存数据库密码。
3. 在「隔离方式」选择「应用表前缀」并填入 `ledger_`，或者选择「独立 Schema」并填入 `ledger_app`。
4. 首次创建表时，勾选「装配时创建缺失的表或 Schema」。可以指定单独的建表数据源，也可以选择「与运行数据源相同」。只访问预置表时关闭该选项。
5. 点击「测试连接」，确认连接正常后保存。保存即可生效，无需重启。测试连接不会执行 DDL，也不代表具备建表权限。
6. 也可先在「插件列表 → 安装插件」上传 JAR。预览提示缺少数据源时点击「配置数据源」，系统会带入插件 ID。保存后自动刷新预览。

前缀和 schema 互斥。表前缀以小写字母开头、下划线结尾，长度 2～32，不能使用 `summer_`、`flyway_` 保留前缀。schema 使用小写字母、数字和下划线，字母开头，最长 48 字符。不能复用系统 schema、相同的 schema、相互包含的表前缀或前缀模式正在共享的库。

默认仅核验已预置的物理表及其主键、列和可空性。MySQL 租户列应为 `VARCHAR(80) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`。开启初始化后，第一次装配会建表，并通过 `ledger__summer_owner` 或 `ledger_app._summer_owner` 标记应用和授权域。初始化不会接管已有的同名业务表。初始化与安装登记分开执行，登记失败时需核对已经创建的对象。运行账号应具备所需的表读取和业务 DML 权限，若存在归属表还需其读取权限。

切换隔离方式或物理位置不会自动搬迁数据。先停用并备份，按相同主键及租户关系迁移，核对行数与授权后再启用。停用和卸载均保留数据。共享账号提供应用级隔离，要求数据库侧独立拒绝越权时应配置受限的专用账号。

## 4. 安装和分配权限

1. 核对源码、JAR、依赖和两种摘要。准备一个未被其他安装占用的插件 ID，确认数据源绑定与本次部署一致。
2. 在「设置 → 平台与系统 → 插件管理 → 插件列表」上传 `build/libs/plugin-data-1.0.0.jar`。预览只解析声明。核对「数据资源」中 `asset` 的读写操作和隔离方式，缺少宿主绑定时禁止安装。
3. 在「访问控制 → 权限管理」绑定菜单 `plugins/plugin-data/inventory` 和需要的 OSGI 接口。列表权限对应 `GET /assets/list`，维护权限可选择 `POST /assets/create`、`PUT /assets/{id}`、`DELETE /assets/{id}`。完整接口前缀为 `/api/v1/enterprises/{enterpriseId}/plugins/plugin-data`。接口数据访问集合变更时需复核新资源的权限绑定。
4. 将权限授予目标租户角色并启用。Bearer 客户端读取需 `enterprise.plugins.read`，写入需 `enterprise.plugins.write`。当前 Web 客户端默认只申请租户插件读取范围。角色和委托范围均需具备。本示例不自动开通写权限。1.0.0 和 1.1.0 仅隔离租户，2.0.0 再按当前成员和部门限制记录。

## 从已发布配置选择分类

默认版本 1.0.0 保留原有打包内容。执行下列命令构建独立的 1.1.0 版本，保留相同的插件 ID、菜单 ID、逻辑表和仓储。自检使用模拟的已发布值和临时 H2 库。这些构建互为独立示例，同一个插件 ID 同时只能安装一种。

```sh
./gradlew :summer-manage-server:bootJar
./gradlew -p docs/guides/examples/plugin-data verifyPlugin -Pvariant=configured
```

管理员发布公开字典 `asset-category` 的可用分类，设置启用的整数参数 `asset.name.max-length`，例如 30。按[配置读取条件](../../summer-plugin.md#已发布配置)授权。新接口 `GET /assets/settings` 与新增、改名、删除分别授权。读取键的变化会改变新增、改名操作的接口资源，安装后需要复核授权。

[控制器](src/configured/java/example/inventory/AssetController.java)在每次新增时读取当前可见的分类选项和名称上限，改名时仅复核上限。[页面](src/configured/resources/ui/inventory.mjs)用分类下拉框和输入长度提示协助录入。1.1.0 不更改原表，分类只参与提交校验。草稿不会修改生效值。发布和回退后点击「刷新」即可看到当前选项和长度。

## 范围版资产台账

```sh
./gradlew :summer-manage-server:bootJar
./gradlew -p docs/guides/examples/plugin-data verifyPlugin -Pvariant=scoped
```

2.0.0 使用[数据资源第二版](src/scoped/summer-plugin.json)。[控制器](src/scoped/java/example/inventory/AssetController.java)沿用原操作路径，列表接受可选的 `page` 和 `size`，从第 0 页开始，每页 1–100 条，返回 `items`、`total`、`page` 和 `size`。新增时校验并保存分类。UI、接口、配置和记录范围均须独立满足授权条件。

| 列 | 规则 |
| --- | --- |
| `category` | `VARCHAR(80)`，新记录保存生效分类值。声明中的旧记录回填值为 `unclassified`，安装不会执行旧表迁移 |
| `owner_id` | `VARCHAR(128)`，从调用者确定负责人 |
| `department_id` | `VARCHAR(64)`，从当前有效任职确定部门。多部门时必须有有效的已选部门 |

范围版需要匹配的结构和可信的记录归属。首次试用请绑定空的业务命名空间。已有表缺列或记录缺失归属时，先核对业务数据和成员、任职关系。平台不会通过换版自动迁移旧表，也不能把安装管理员设为默认负责人。保留原数据并在准备好所需结构和归属后再启用。

在访问控制中把 DATA 范围权限关联到台账操作的接口权限，将两者授予对应的租户角色。范围沿用本人、本部门、本部门及下级、指定部门和当前租户全部。指定部门的输入必须来自当前租户的已授权部门记录。平台部门不能用作租户部门。测试中的指定部门采用隔离库中预置的租户策略，本次未新增租户选部门的管理界面。

[仓储](src/scoped/java/example/inventory/AssetRepository.java)只编写逻辑表 SQL。服务端在列表和总数上应用同一范围。更新和删除同时匹配当前租户、范围、ID 及版本。范围表写入使用同一 JDBC 事务，插件方法只使用默认的 `REQUIRED` 传播方式。宿主在同一业务库维护 `_summer_owner` 和 `_summer_write`，不得在插件 SQL 中直接访问。数据源初始化权限、写回执、投递与恢复参见[开发指南](../../summer-plugin.md#业务表与写入)。

## 明细与附件版 2.1.0

本版本使用 [2.0.0 控制器和仓储](src/scoped/java/example/inventory/)，新增[明细控制器](src/extended/java/example/inventory/AssetDetailController.java)、[附件控制器](src/extended/java/example/inventory/AssetFileController.java)和[交互页面](src/extended/resources/ui/inventory.mjs)。原有三个版本仍可分别构建。

```sh
./gradlew :summer-manage-server:bootJar
./gradlew -p docs/guides/examples/plugin-data verifyPlugin -Pvariant=extended
```

在「插件管理 → 插件列表」上传 `build/extended/libs/plugin-data-2.1.0.jar`。预览应显示一个菜单、11 个独立操作、`asset` 的明细投影和 `asset-document` 文件分类。自检使用临时 H2 验证数据源和插件装配，不会自动分配角色或选择文件库。

1. 绑定空的表前缀或独立 Schema，并按需显式初始化。保留业务字段和归属范围，宿主另外维护 `_summer_instance`、`_summer_change`。旧数据缺列或归属不完整时停止装配。不能用默认管理员充当原记录负责人。
2. 配置已发布的 `asset-category` 和有效的 `asset.name.max-length`。让调用者同时具备原字典与参数接口及关联数据范围。平台内的「本人」范围要求有对应记录的归属。租户角色另行绑定菜单、每个所需操作和记录范围。写请求需令牌具备 `enterprise.plugins.write`，查询需 `enterprise.plugins.read`。
3. 要使用附件，在「文件管理 → 文件存储策略 → 插件附件」新增策略。填入 `plugin-data` 和 `asset-document`，选择已登记的文件库和文件夹。未关联保留时间、关联后保留时间需要由使用方确认，未配置用途默认拒绝。上传只创建暂存引用，点击「关联到资产」后才能列出和下载。
4. 在资产台账新增记录，点「详情」核对版本，再改名重新读取。点「附件」选择不超过 256 KiB 的测试文件。分别验证上传、关联、下载和删除。在另一租户使用原 ID 或附件引用应被拒绝。撤销下载权限后发起新下载应返回 403。

接口前缀为 `/api/v1/enterprises/{enterpriseId}/plugins/plugin-data/assets`。下表列出对原五个操作的补充。

| 操作 ID | 相对方法与路径 | 使用方式 |
| --- | --- | --- |
| `detail` | `GET /{id}/detail` | 通过 `PluginAccess.read(id)` 读取已声明字段。每次复查记录范围和版本，列表不缓存 |
| `uploadAttachment` | `POST /{id}/attachments/upload` | SDK 接收 `file` 并生成幂等键。宿主校验名称和内容后返回临时引用 |
| `linkAttachment` | `POST /{id}/attachments/{reference}/link` | 仅原上传者可把暂存引用关联到同一资产实例 |
| `listAttachments` | `GET /{id}/attachments` | 只返回当前主体可用的已关联引用、名称和字节数 |
| `downloadAttachment` | `GET /{id}/attachments/{reference}` | 每次由宿主重新鉴权并触发下载，不保存对象地址 |
| `deleteAttachment` | `DELETE /{id}/attachments/{reference}` | 先持久化删除请求，再删除底层文件。重复请求不会重复关联或恢复可见性 |

```js
const uploaded = await api.call('uploadAttachment', { path: { id }, file });
const path = { id, reference: uploaded.id };
await api.call('linkAttachment', { path });
await api.call('downloadAttachment', { path });
await api.call('deleteAttachment', { path });
```

附件仅本人可见。删除资产后旧附件引用失效，物理对象到达已配置的寿命后清理。需要立即回收时先删除附件再删除资产。检查附件存储异常时按[存储与恢复约定](../../../adr/0073-control-plugin-attachments-and-configuration-reads.md)处理，勿手动覆盖受管文件。
