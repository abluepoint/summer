# Summer OSGi 插件模块设计（Felix + Karaf Features Core）

2026-12-19 · 设计提案 · 基于 Summer 工作树 `fdd3826f4` 及当日本地变更。文中的设计目标分阶段落地。

**当前进度（2026-12-30）**　插件只支持 `OSGI` 来源。已实现单节点运行时、平台生命周期、租户动态菜单、随包 UI 和动态 HTTP 操作授权。受信任 Bundle 支持[Spring MVC 控制器](../adr/0066-spring-mvc-plugin-controllers.md)与原有 `PluginEndpoint` 两种方式，保留统一的 OSGi 审核、生命周期和授权。配置与验证方式见[插件接入指南](../guides/summer-plugin.md)。已接入[插件数据资源](../adr/0067-plugin-data-source-isolation.md)，支持按应用表前缀或独立 schema 隔离。[版本化扩展点和已发布配置读取](../adr/0069-version-plugin-extension-points-and-configuration-reads.md)、[受控增列、归属回填、记录范围和写入回执](../adr/0070-upgrade-and-authorize-plugin-data.md)已在本机实现。通用脚本迁移、缓存隔离和多节点发布仍为设计目标。

当前开放清单、实测范围和后续条件见[插件扩展点清单与推进计划](./plugin-extension-roadmap.md)及[验收记录](../acceptance/plugin-extensions/README.md)。文中的 `asset-ledger` 为早期设计示意。可构建的插件 ID 为 `plugin-data`，正式契约以[接入指南](../guides/summer-plugin.md)为准。

## 1. 一次安装能做什么

**平台管理员一次安装一个插件版本，节点按一个根 Feature 装配整组 Bundle。** Spring Boot 继续承载管理服务，每个节点内嵌一个 Apache Felix Framework。Karaf Features Core 读取 `features.xml`，解析并安装根 Feature 和它依赖的共享 Feature。Felix 负责包解析、类加载、Bundle 生命周期与 OSGi 服务注册。Summer 通过「设置 → 平台与系统 → 插件管理 → 插件列表」统一管理登记、启停、升级、回退、诊断、卸载和操作记录。

注册表目前接受菜单页面、HTTP 接口、数据资源和已发布配置读取四类声明，数据资源同时支持第 1 和第 2 主版本。主 Bundle 可一并交付自定义 React 页面、样式、菜单、Java 服务和逻辑表声明。简单插件只需这一个业务 JAR，复杂插件可以附带支持 Bundle 或引用已审核的共享库。Summer UI 一次性接入通用加载器后，安装时自动登记并校验页面，启用且授权后菜单自动出现，打开时才加载对应版本的代码。新增页面、升级和回退都无需重新发布宿主前端。

以[范围版资产台账](../guides/examples/plugin-data/src/scoped/summer-plugin.json)为例。安装包声明一个菜单，提供配置、列表、新增、改名和删除五个操作。平台将菜单和两个读接口绑定到「查看资产」，将三项写操作绑定到「维护资产」。租户为角色授予相应权限和数据范围。假设小陈只有查看资格，范围为本人，他可以从菜单进入，只能看到自己负责的资产，直接调用改名接口仍被拒绝。停用后下一次请求即被拒绝，原数据、布局和既有授权保留。

每个插件全平台使用一个生效版本。各节点装配相同的制品，租户按现有角色和成员关系获得使用资格。**Feature 安装成功、插件启用、用户获权是三个独立条件。** 若后续要给指定租户单独开通，可在菜单、接口和数据访问共用的可用性检查中增加租户开通条件，无需为每个租户安装一份 Feature。

```mermaid
flowchart TB
    Control[受信任插件管理] --> State[(版本与启停状态)]
    Control -->|审核整组制品| StoreFiles[不可变制品库]
    subgraph Node[Spring Boot 节点内的插件运行时]
        Adapter[宿主适配器] -->|FeaturesService| Core[Karaf Features Core]
        Core -->|按 Feature 装卸| Runtime[Felix 中的 Bundle]
        Runtime -->|跟踪主 Bundle 服务| Registry[扩展点注册表]
        Runtime -->|读取主 Bundle 资源| Assets[页面模块与样式]
    end
    StoreFiles -->|本地仓库与制品| Adapter
    State -->|按目标修订装配| Adapter
    Registry -->|按生效修订发布| Menu[菜单与导航授权]
    Menu --> UI[Summer UI]
    Assets -->|按授权与版本加载| UI
    Registry --> HTTP[接口目录与路由]
    UI -->|发起请求| Gate[接口鉴权与校验]
    HTTP --> Gate
    Gate -->|按操作调用| Handler[插件服务]
    Handler --> Ports[宿主受控服务]
    Ports --> Config[字典与参数]
    Ports --> Shared[文件与审计]
    Ports --> Store[数据范围与事务]
    Store --> DB[(插件独立库)]
    Store --> Cache[Summer Cache]
```

### 选定的运行时与构建工具

运行时基线为 Java 21。2026-12-19 的样例覆盖范围见第 10 节。

| 组件 | 基线 | 在 Summer 中的职责 |
| --- | --- | --- |
| [Apache Felix Framework](https://felix.apache.org/documentation/subprojects/apache-felix-framework/apache-felix-framework-launching-and-embedding.html) | `org.apache.felix.framework` 8.1.0 | 由宿主通过 `FrameworkFactory` 启动，提供标准 OSGi 运行环境 |
| Felix Config Admin | `org.apache.felix.configadmin` 1.10.0 | 为 Features Core 提供 `ConfigurationAdmin` 服务。业务配置继续通过 Summer 的参数和字典接口读取 |
| [Karaf Features Core](https://github.com/apache/karaf/tree/karaf-4.5.0/features/core) | `org.apache.karaf.features.core` 4.5.0 | 以 Bundle 运行在同一个 Felix 中。通过 [FeaturesService](https://github.com/apache/karaf/blob/karaf-4.5.0/features/core/src/main/java/org/apache/karaf/features/FeaturesService.java) 管理仓库、依赖解析和整组装卸 |
| [bnd](https://bnd.bndtools.org/) | 构建期工具，版本随 Gradle 接入时锁定 | 生成和检查 Bundle 清单、包导入与导出，不参与节点运行 |

**选型理由。** Felix 可直接嵌入现有启动器。引入 Features Core 后，Summer 只需声明每个插件依赖哪些组件，由 Features Core 计算多个插件共存时需要保留的 Bundle。早期样例也验证了 [Equinox](https://equinox.eclipseprojects.io/) 的单包加载能力。Summer 已有扩展点和权限目录，本方案只部署 Felix 一种 Framework。

**裁剪范围。** 沿用 Spring Boot 启动器、Summer 管理页和日志系统。不部署 Karaf 发行版，不引入 Shell、SSH、WebConsole、JAAS、Instance、Deployer、独立日志栈或 Karaf 远程管理入口。Features Core 自带的管理代码与外接 JMX 管理服务分开核查，验收时检查实际 MBean 和监听端口。使用本地 `file:` 仓库，无需 Pax URL Maven。此选择依据 [4.5.0 的启动依赖](https://github.com/apache/karaf/blob/karaf-4.5.0/features/core/src/main/java/org/apache/karaf/features/internal/osgi/Activator.java)，变更版本需复验。

**依赖成本。** 样例启动业务插件前有三个活动 Bundle，包含 Felix 系统 Bundle。宿主类路径还提供 SLF4J、Jakarta XML Binding API 与 JAXB 运行库、Activation、Felix CM JSON 和 JSON-P 等依赖。实际部署需要核对宿主版本、服务提供者加载及包导出，不能按三个 JAR 估算体积或内存。

## 2. 现有能力与改造位置

| 现有实现 | 设计中的变化 |
| --- | --- |
| [PluginCatalog、PluginService](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/plugin/) 读取宿主审核清单，`summer_plugin` 保存 OSGi 登记状态 | 只允许 `OSGI`。登记、启停、升级和回退统一走 `OsgiPluginOperations`。客户端不能指定来源，关闭运行时不会加载其他插件 |
| [菜单目录与导航](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/application/permission/) 按平台发布版本、布局和当前授权生成菜单 | 插件贡献合入同一平台清单，导航额外检查生效版本、插件状态与授权域 |
| [菜单路由解析](../../summer-ui/src/menu/access.ts) 会过滤未知页面，[布局](../../summer-ui/src/layout.tsx) 通过 `import.meta.glob` 解析编译期页面 | 增加一个本地 `PluginPageHost`，把合格的动态页面加入路由解析和组件装载两个环节 |
| [InterfaceResourceContributor](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/resource/InterfaceResourceContributor.java) 提供接口目录元数据，[InterfaceRuntimeAdapter](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/infrastructure/permission/InterfaceRuntimeAdapter.java) 负责实际映射 | 同一份已发布路由描述同时生成目录和运行时映射，每个操作拥有独立接口资源 |
| [DataResourceRegistry](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/application/data/DataResourceRegistry.java) 当前为固定资源表 | 保留内置资源，增加受控的插件资源提供者，接入现有读取范围、写事务和条件更新 |
| [Summer Cache](../guides/summer-cache.md) 已支持本地、Redis、版本证明与事务失效 | 增加固定的插件缓存区域和按调用绑定的访问接口，复用现有版本表和后台同步 |

**历史数据。** [V1_0_37](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_37__osgi_only_plugins.sql) 将非 OSGi 登记归档至 `summer_plugin_archive`。历史摘要和授权不产生 OSGi 信任。旧“客户洞察”专用页面与摘要接口退役，原菜单身份与授权记录保留，不合并、不转授。后续功能须通过审核过的 OSGi 发布清单交付。

## 3. 宿主与扩展点

### 模块分工

按 [ADR 0002](../adr/0002-separate-capability-assembly-and-entry-points.md) 和 [ADR 0034](../adr/0034-organize-packages-by-responsibility-and-role.md) 添加可选能力。业务权限、平台菜单及 MySQL 实现仍归管理服务。

| 模块 | 职责 |
| --- | --- |
| `summer-plugin` | `api` 提供按插件版本准备、核验、释放和查询的宿主接口，`spi` 提供插件服务与扩展点契约，`internal` 封装 Felix 启停、FeaturesService 调用、服务跟踪和引用释放 |
| `summer-plugin-spring` | 构建时从控制器生成 HTTP 声明，运行时复核映射，管理 Bundle 私有 Spring 上下文、注入、事务和对象转换 |
| `summer-plugin-autoconfigure` | 按配置装配运行时、节点目录与宿主扩展点，接入 Spring 启停和就绪检查 |
| `summer-plugin-starter` | 仅组合依赖，由 `summer-manage-server` 显式引入。其他使用聚合 Starter 的应用无需启动 OSGi |
| `summer-manage-server` | 沿用 `sample.plugin`，负责制品信任、登记、资源发布、租户授权、持久化、缓存和审计适配 |
| `summer-ui` | 保留插件管理页，增加通用页面容器、随包资源加载器和版本化 UI SDK |

同步维护 [settings](../../settings.gradle.kts)、[模块依赖白名单](../../build.gradle.kts)、版本目录和 `summer-dependencies`。插件编译时以 `compileOnly` 引用版本化 SPI，使用 bnd 构建标准 Bundle。Felix 与 Karaf 类型仅用于内部适配，不能进入业务 SPI 或管理接口。禁止把管理服务、Spring 容器、数据库或 Redis 客户端作为插件依赖导出。

### 谁定义扩展点，谁提供实现

宿主安装具名、带主版本的 `ExtensionPoint<T>`，由它定义声明格式、允许的服务类型、冲突键、准备和撤销逻辑。插件在 `META-INF/summer-plugin.json` 中提供声明，需要执行代码的贡献再通过 OSGi 注册服务。声明是可持久化的数据，服务实例仅存在于节点内存。

| 扩展点 | 声明与实现 | 冲突与退出 |
| --- | --- | --- |
| `summer.ui.menu@1` | 菜单元数据、页面标识和随包 UI 模块，由宿主加载。允许一个插件声明多个独立页面 | 菜单 ID 和路径全局唯一。停用时隐藏并卸载页面，保留布局 |
| `summer.data.resource@1` | 声明逻辑表结构与允许读写的插件操作。宿主向 Spring 插件提供受控 `DataSource` Bean | 按应用分配不重叠的表前缀或 schema，停用后连接失效，保留数据 |
| `summer.http.endpoint@1` | 方法、相对路径、字段契约及 Spring 控制器方法或 `PluginEndpoint` 服务 | 每个操作恰好对应一个同 Bundle 的处理方法。停用时先拒绝新调用，再释放服务 |
| `summer.data.resource@2` | 可兼容新增列、回填策略和可选归属列映射 | 范围表写入使用业务库回执。审批、绑定、当前修订或归属失效时停止升级 |
| `summer.configuration.read@1` | 按操作列出字典和参数键 | 同时校验当前成员的业务操作、原配置资源和数据范围，回收过期调用 |

宿主可使用 [ExtensionPoint](../../summer-plugin/src/main/java/com/abluepoint/summer/plugin/api/ExtensionPoint.java) 注册适配器。以下省略内部记录和关闭句柄定义。

```java
public interface ExtensionPoint<T> {
    Key key();
    T validate(Contribution item);
    Prepared prepare(PluginSnapshot owner, T contribution);
}

public interface PluginEndpoint {
    void verify();
    PluginResult invoke(PluginRequest request, PluginAccess access);
}
```

- `validate` 只读并规范化声明。按 `(pluginId, pointKey, contributionId)` 去重，未知点、主版本不符、重复服务、冲突路径或越权引用均拒绝整版。可选点缺失仅在明确声明可选且无其他贡献依赖时跳过。
- `prepare` 生成待切换的不可变条目和可重复关闭的句柄。全部准备成功后一次替换该插件的本地快照。失败按相反顺序释放，尚未发布的条目不能接收请求。
- `PluginRequest` 携带已验证的业务输入、请求编号和宿主确定的租户 ID。平台操作不带租户 ID。`PluginAccess` 由宿主按插件、版本、实际操作、主体与域创建，仅在本次调用内有效。插件不能传入另一插件 ID、替换租户、索取原始令牌或从容器按名取得 Bean。
- **增加其他扩展点**时，例如对接现有任务调度，只增加 `summer.task.handler@1` 的类型、校验器、调度适配器和收回测试，在宿主注册该点。既有安装流程遍历所有点，不增加按插件名称或点类型分支。宿主首次支持新类型需发布相应适配器，后续插件使用该点可以独立安装。

### 节点如何启动与关闭

1. **初始化 Felix。** 由 Spring 在进程内通过 `FrameworkFactory` 启动唯一的 Felix。显式设置 `karaf.home`、`karaf.base`、`karaf.etc`、`karaf.data` 及 Felix 存储目录。前四项是 JVM 级属性，启动前检查冲突。每个节点使用自己的可写目录，启动级别须能覆盖待启动的 Bundle。
2. **启动基础服务。** 宿主直接安装并启动 Felix Config Admin 和 Karaf Features Core，等待 `ConfigurationAdmin` 和 `FeaturesService` 就绪。两个基础 Bundle 随宿主锁定版本，不由业务 Feature 管理。超时则拒绝插件装配并报告缺失服务。
3. **装配业务插件。** 运行时适配器只通过 `FeaturesService` 注册本地仓库、安装和卸载指定版本的根 Feature。每个节点串行执行会改变依赖关系的操作。Summer 跟踪实际服务及资源，不另写依赖解析器，也不对受管 Bundle 单独调用 `start`、`stop`、`update` 或 `uninstall`。
4. **关闭节点。** 先退出流量、排空调用并释放扩展点与跟踪器，再按 [OSGi 生命周期](https://docs.osgi.org/specification/osgi.core/8.0.0/framework.lifecycle.html) 停止 Framework 并等待结束。节点关闭不修改平台启停状态。

### 类加载与服务归属

宿主按 [Felix 嵌入指南](https://felix.apache.org/documentation/subprojects/apache-felix-framework/apache-felix-framework-launching-and-embedding.html) 经 `org.osgi.framework.system.packages.extra` 导出 SPI 和基础服务必需的包，业务 Bundle 用 [Import-Package 版本范围](https://docs.osgi.org/specification/osgi.core/8.0.0/framework.module.html) 引用同一份类型。按清单分别检查基础和业务 Bundle 的导入。业务包不得复制 SPI、通配动态导入或向宿主全包委派。适配器使用 Features Core 导出的 API 类型，避免 Spring Boot 类路径的第二份 `FeaturesService` 导致类型不匹配。

主 Bundle 用 `BundleActivator` 注册业务服务，[ServiceTracker](https://docs.osgi.org/specification/osgi.core/8.0.0/util.tracker.html) 跟踪增删。宿主以根 Feature 对应的主 Bundle 和已核验制品确定身份，再匹配操作 ID。共享库和支持 Bundle 无权声明菜单、迁移或接管端点。按 [OSGi 服务规范](https://docs.osgi.org/specification/osgi.core/8.0.0/framework.service.html) 处理注销，撤销路由引用、释放服务并清除类加载器相关引用。启动和停止回调不执行迁移、发权限或启动自管后台任务。

同 JVM 只接受平台审查的代码。[Felix 8 升级说明](https://felix.apache.org/documentation/subprojects/apache-felix-framework/apache-felix-framework-8-upgrade-guide.html) 明确移除了 OSGi 安全层。类加载隔离、签名和受控 API 不能阻止恶意代码利用进程已有的文件、网络和内存权限。需要执行不受信任代码时应使用独立进程、独立凭据与资源配额，沿用这里的接口和授权契约。

## 4. 资产台账如何交付

### 4.1 一个发布版本包含什么

| 对象 | 资产台账示例 | 约束 |
| --- | --- | --- |
| Summer 插件 | `asset-ledger` | 平台管理、授权和审计的稳定身份，沿用 `pluginId` |
| 根 Feature | `summer-plugin-asset-ledger/1.0.0` | 每个插件版本对应一个根 Feature，名称由宿主按插件 ID 分配，版本与发布版本一致 |
| 主 Bundle | `com.example.asset.ledger/1.0.0` | 每个根 Feature 恰有一个，拥有业务声明、页面、迁移和操作实现。支持 Bundle 随根 Feature 管理 |
| 共享 Feature | `summer-shared-asset-api/1.0.0` | 由平台审核，供资产台账、资产报表等根 Feature 依赖，不能作为业务插件启用或授权 |

受信任目录保存发布者、根 Feature、主 Bundle、全部依赖的精确版本、每个制品的 SHA-256 和审核结果。用规范化发布清单的 SHA-256 作为 OSGi 来源的 `artifactDigest`，覆盖主包、支持包、共享库各自的标识、版本、摘要和依赖关系，排除节点本地绝对路径。每个 Feature 的名称和版本只能对应一份定义，同一 Bundle 标识和版本只能对应一份内容。共享库变更须发布新版本，并重新审核引用它的插件版本。

当前单节点实现支持上传主 JAR 进行静态预览。服务端解析声明和 Bundle 头，按真实制品摘要及身份匹配审核清单。制品优先从只读目录读取，未预置的审核主包保存在 `work-directory/uploads/`。预览不会启动插件或变更业务授权。确认安装后，登记接口使用受信任的发布清单摘要，重新校验主包和依赖。详见[上传与审核](../guides/summer-plugin.md#上传与审核)。

多节点设计拟复用 [文件存储库](../../README.md#平台文件存储库) 及专用存储策略保存不可变制品。登记接口只选择已审核的发布版本。节点拉取并逐件核验后原子落盘，按版本或摘要分配不可变路径。即使只改 UI 也不得在原 URI 覆盖 JAR，避免 Features Core 复用旧下载缓存。安装前检查文件归属和真实路径，拒绝路径越界和符号链接绕行。

### 4.2 节点生成的本地仓库

每个节点根据已审核清单生成 [Karaf Features 仓库描述](https://karaf.apache.org/manual/latest/#_provisioning)，每个 Feature 版本一份 `features.xml`。仅允许明确列出的 Feature 依赖和指向本地制品目录的 `file:` Bundle URI。节点根目录可不同。管理接口不接收用户提供的 XML、URI 或任意仓库地址。首版不生成嵌套仓库、远程下载、配置写入、脚本或覆盖规则。

先注册共享库仓库。该 Feature 只作为依赖，由引用它的根 Feature 带入，不单独调用安装。

```xml
<features xmlns="http://karaf.apache.org/xmlns/features/v1.6.0" name="shared-asset-api-1.0.0">
  <feature name="summer-shared-asset-api" version="1.0.0">
    <bundle>file:///var/lib/summer/plugins/asset-api/1.0.0/asset-api.jar</bundle>
  </feature>
</features>
```

再注册资产台账仓库。依赖范围 `[1.0.0,1.0.0]` 只接受已审核的共享库版本。资产报表使用独立的根 Feature 和主 Bundle，引用同一份共享 Feature。

```xml
<features xmlns="http://karaf.apache.org/xmlns/features/v1.6.0" name="asset-ledger-1.0.0">
  <feature name="summer-plugin-asset-ledger" version="1.0.0">
    <feature version="[1.0.0,1.0.0]">summer-shared-asset-api</feature>
    <bundle>file:///var/lib/summer/plugins/asset-ledger/1.0.0/asset-ledger.jar</bundle>
  </feature>
</features>
```

宿主用 Features Core 随包的 `karaf-features-1.6.0.xsd` 离线校验结构，再逐项对照受信任发布清单、路径及制品摘要。4.5.0 默认实现的 `validateRepository(URI)` 会抛出 `UnsupportedOperationException`，不能承担这一步。

运行时适配器核对已注册仓库后，对缺失项调用 `addRepository(uri, false)`，随后调用 `installFeature("summer-plugin-asset-ledger", "1.0.0")`。禁止省略版本选择最新版。Feature 声明决定装入哪些制品，Bundle 的包导入和导出决定 Java 类型实际连接到哪个提供者。发布前还要核对实际提供者及服务调用结果。

### 4.3 主 Bundle 与业务声明

主 Bundle 保持 [ADR 0062 提案](../adr/0062-install-plugin-pages-with-bundles.md) 定义的前后端同包交付。新增的仓库描述只承担装配职责，菜单、接口与数据授权仍读取 `META-INF/summer-plugin.json` 及 Summer 的权限目录。

```text
asset-ledger/1.0.0/asset-ledger.jar
├── META-INF/MANIFEST.MF
├── META-INF/summer-plugin.json
├── ui/assets.mjs                         # 自定义页面，已构建的独立 ES 模块
├── ui/assets.css                         # 可选，样式限定在本页内
├── db/migration/V1__assets.sql
└── com/example/assets/…                 # 激活器与三个操作的服务实现
```

宿主把主 Bundle 标识和版本与目录中的发布者、`pluginId`、根 Feature 和制品摘要绑定。SPI 版本、Bundle 版本、数据库迁移版本、缓存格式分别管理。以下为拟定的清单关键项，`com.example.asset.api` 由共享 Bundle 导出，最终包由 bnd 生成完整导入与换行。

```text
Bundle-ManifestVersion: 2
Bundle-SymbolicName: com.example.asset.ledger
Bundle-Version: 1.0.0
Bundle-Activator: com.example.assets.AssetActivator
Import-Package: org.osgi.framework,
 com.example.asset.api;version="[1.0,2.0)",
 com.abluepoint.summer.plugin.spi;version="[1.0,2.0)"
```

`AssetActivator.start` 在本 Bundle 的 `BundleContext` 注册三个服务。以下是其中一个，其他两个使用 `list`、`rename`。停止时逐一注销。服务只在本节点内有效。

```java
var properties = new Hashtable<String, Object>();
properties.put("summer.endpoint.id", "detail");
registrations.add(context.registerService(
    PluginEndpoint.class, new AssetDetailEndpoint(), properties));
```

Spring 插件由构建工具生成组件与操作清单，准备时通过主 Bundle 类加载器核对类型归属和实际映射。原始 SPI 插件由宿主以 `ServiceReference.getBundle()` 定位已核验版本。该版本下的 `summer.endpoint.id` 必须与下列声明逐项匹配。登记时验证 SPI 范围和 Bundle 导入范围一致，准备时验证实际服务类和调用签名，将规范化后的处理器身份持久化，供所有节点扫描。

```json
{
  "pluginId": "asset-ledger",
  "displayName": "资产台账",
  "spiRange": "[1.0,2.0)",
  "uiSdkRange": "[1.0,2.0)",
  "domain": "TENANT",
  "resources": [
    {"id": "asset", "table": "asset", "owner": "owner_id", "department": "department_id"}
  ],
  "cache": [
    {"id": "detail", "resource": "asset", "format": 1, "profile": "user-strict"}
  ],
  "extensions": {
    "summer.ui.menu@1": [
      {
        "id": "assets",
        "clientCode": "web",
        "titleKey": "资产台账",
        "sortOrder": 100,
        "page": {
          "kind": "react-esm.v1",
          "module": "ui/assets.mjs",
          "style": "ui/assets.css",
          "endpoints": ["list", "detail", "rename"]
        }
      }
    ],
    "summer.http.endpoint@1": [
      {
        "id": "list", "method": "GET", "path": "/assets",
        "resource": "asset", "action": "read",
        "fields": [
          {"param": "page", "style": "pluginPage", "required": false},
          {"param": "size", "style": "pluginSize", "required": false}
        ]
      },
      {
        "id": "detail", "method": "GET", "path": "/assets/{id}",
        "resource": "asset", "action": "read", "cache": "detail",
        "fields": [{"param": "id", "style": "pluginRecordId"}]
      },
      {
        "id": "rename", "method": "PATCH", "path": "/assets/{id}",
        "resource": "asset", "action": "update", "consumes": "application/json",
        "fields": [
          {"param": "id", "style": "pluginRecordId"},
          {"param": "name", "style": "pluginName"},
          {"param": "version", "style": "pluginVersion"}
        ]
      }
    ]
  }
}
```

本例的具名 Style 由宿主新增，`pluginPage` 为从 0 开始的非负整数，`pluginSize` 为 1–100，缺省分别取 0、20。`pluginRecordId` 为 1–64 位字母、数字或短横线，`pluginName` 为非空白且最多 120 字符，`pluginVersion` 为正长整数。字段默认必填且不可为 null。列表返回 `items` 和 `total`，详情返回 `id`、`name`、`version`，修改时从当前详情携带版本。服务只收到本操作声明的输入。

## 5. 菜单和页面如何生效

### 5.1 菜单和路由

1. **生成标识。** 新菜单使用 `plugins/{pluginId}/{id}`，本例为 `plugins/asset-ledger/assets`，路径固定为 `/plugins/asset-ledger/assets`。ID 限 160 字符，校验路径、父项、客户端字典、循环与重名。插件只拥有自己的节点，可申请挂在已有目录下。移除有外部子项的目录前要求先调整布局。
2. **合并清单。** 复用 `MenuCatalogService` 与 `MenuPublicationState`，在平台发布锁内读当前清单，按归属合并，递增版本并完整发布。先比较上次插件默认值、当前人工值和新默认值，保留人工标题、顺序、父级、客户端和启停设置。冲突先展示差异。菜单编辑器和原有全量同步都经过相同的归属校验，防止旧客户端漏传插件项后将其删除。未初始化目录先完成宿主初始化，已主动发布的空清单不能被自动补回。
3. **判定可见。** `MenuNavigationService` 在构造祖先链之前检查插件状态、域、客户端和适用租户，再沿用当前成员、角色、菜单授权及父级启用检查。保留 `navOnly` 和 `pageEligible` 的区别。把插件发布修订纳入导航读前读后校验。租户与平台分别走各自的 `authorization/navigation`，平台项进入租户外壳时仍需独立平台资格。
4. **随菜单下发页面身份。** 在符合访问条件的导航项中增加可选的 `pluginPage`，包含插件 ID、安装标识、页面 ID、域、当前生效修订、UI SDK 范围、模块和样式的 SHA-256、允许展示的操作提示及调用模板。路径、脚本和样式不能通过菜单编辑器修改。只在已审核版本中保留包内文件名。导航不携带代码、脚本 URL、令牌、物理表或 Java 类名。
5. **动态加入路由。** [导航客户端](../../summer-ui/src/menu/api.ts) 保留经授权的 `pluginPage`，随 `items` 进入 [菜单状态](../../summer-ui/src/main.tsx) 的比较，确保只升级页面也能触发更新。[平台入口合并](../../summer-ui/src/menu/managementNavigation.ts) 要同时校验平台授权和页面归属。仅对 `enabled && pageEligible && !navOnly` 的合法插件项，在 [useRoute](../../summer-ui/src/routes.ts) 调用 `resolveMenuRoutes` 前注入候选路由，`getFlattenRoutes` 给它们分配本地 `PluginPageHost`。内置页面继续走 [Vite 2 的 glob 导入](https://v2.vitejs.dev/guide/features.html#glob-import)。直接打开书签也要先等当前身份的导航结果。

### 5.2 从 JAR 到浏览器

**插件构建。** 首版采用原生 ES 模块。插件作者可用 React、TypeScript 和 JSX 编写完整页面，自行构建后一次打包。每页输出一个无外部导入的 `.mjs` 和可选的 `.css`，私有 JS 依赖合入模块，图片、字体和语言资源打入产物。构建检查禁止未解析的包名、二次加载的代码块、外部脚本、CSS 外链与全局覆盖。复用宿主提供的 React 和 Arco 组件。需要跨插件共享复杂依赖或大量独立分块时，再评估 [Module Federation 运行时](https://module-federation.io/guide/runtime/runtime-api.html) 的远程注册与版本协调成本。

**安装校验。** 装配前静态校验主 JAR 和 UI SDK 范围。根 Feature 安装后，只从已核验的主 Bundle 通过 [Bundle.getEntry](https://docs.osgi.org/specification/osgi.core/8.0.0/framework.lifecycle.html) 读取声明的 `ui/` 资源。仅允许规范化的包内相对文件名。拒绝重复条目、越界路径、错误类型、超出解压限制的文件和未声明的端点。宿主从已验证的字节生成不可变资源索引与各文件摘要。所有服务节点均核对同一组摘要，UI 或后端任一项未就绪都不能发布新版。

**装载。** 例如打开资产台账，宿主用 `pluginPage` 的稳定标识构造两个同源读取请求。路径末段仅可为 `module` 或 `style`，没有任意文件读取参数。

```text
GET /api/v1/enterprises/{enterpriseId}/plugin-ui/{pluginId}/{installId}/{revision}/{pageId}/{asset}
GET /api/v1/platform/plugin-ui/{pluginId}/{installId}/{revision}/{pageId}/{asset}
```

- 这两个固定 MVC 入口按 `@Field` 与具名 Style 声明全部路径字段。按精确处理器纳入宿主的受控资源读取，复用导航的身份、成员、域、客户端和实际页面资格检查，另校验安装标识、生效修订、当前节点摘要和文件归属。客户端编码按当前 `web` 入口由宿主确定。不得给整个路径前缀免鉴权，也不能让一项通用下载权限解锁所有插件。成功通过 `@RawResponse` 返回原始字节，带正确类型、`nosniff` 和 `Cache-Control: private, no-store`。过期修订不重定向到新版本。
- 宿主沿用 [Axios 的内存令牌拦截器](../../summer-ui/src/auth/requests.ts)，按 `arraybuffer` 获取资源。先核对状态、类型、长度及当前上下文，再用 [Web Crypto](https://developer.mozilla.org/en-US/docs/Web/API/SubtleCrypto/digest) 比较导航中已核验的摘要。两份资源均通过才创建临时 Blob URL。用 `import(/* @vite-ignore */ url)` 装载模块，样式用页面专属 `link`。禁止把令牌拼进 URL、把响应当字符串执行或在失败时跳过校验。现有 [Vite 代理](../../summer-ui/vite.config.ts) 和 [Caddy 入口](../../summer-ui/deploy/Caddyfile) 已转发 `/api`。
- 部署需具备安全上下文，并核对实际 [CSP](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/Content-Security-Policy) 是否批准模块及样式使用 Blob URL。该授权会扩大同页可执行脚本来源，不能在安装插件时自动放宽站点策略。策略不允许就阻止启用并提示原因。首版只接受与宿主代码同等信任的 UI，同页模块可以接触 DOM 和浏览器 API，SDK 无法提供安全沙箱。第三方不受信任 UI 需另行设计独立来源、沙箱和消息授权。

### 5.3 页面与宿主的契约

插件导出 `createPage({React, ui})`，返回 React 组件。宿主在现有 React 树中渲染它，由此共用主题、语言、路由和[同一 React 实例](https://react.dev/warnings/invalid-hook-call-warning)。下面是一个可自定义交互的入口节选，展示插件如何使用现有按钮和列表接口。

```js
export function createPage({ React, ui }) {
  return function Assets({ api }) {
    const [total, setTotal] = React.useState(null);
    async function load() {
      const result = await api.call('list', { query: { page: 0, size: 20 } });
      setTotal(result.total);
    }
    return React.createElement(ui.Button, { onClick: load },
      total === null ? '查询资产' : '可见资产 ' + total + ' 项');
  };
}
```

- SDK 按页面声明和当前授权提供 `api.call`、可用动作提示、语言、主题及受控导航。业务请求沿用 `apiRequest`，由宿主补齐路径与身份，不向组件传递原始凭据。请求附带当前安装标识和生效修订，服务端在执行前及写事务内复核，避免旧版页面写入新版接口。菜单授权、操作提示均不替代接口和记录授权。
- 模块顶层和工厂不保存业务状态。页面实例按账号上下文、域、安装标识、修订和页面 ID 区分。CSS 选择器始于插件根节点，浮层绑定本页容器，停用时销毁。页面异常由局部错误边界处理，不能拖垮整个管理台，也不能回退到旧版脚本。

### 5.4 已打开的页面怎样自动更新

| 触发动作 | 宿主行为 |
| --- | --- |
| 安装、启用或首次授权 | 安装阶段校验并登记页面。启用和权限变更提交后，当前窗口调用 [requestMenuRefresh](../../summer-ui/src/menu/refresh.ts)。有资格的用户自动收到菜单，首次进入才执行 JS |
| 其他窗口或设备仍在使用 | 复用 [SystemMessageStream](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/identity/SystemMessageStream.java) 的会话有效性检查和 SSE 发送机制，新增面向已登录页面外壳的导航变更通知。不能依赖 [收件箱组件](../../summer-ui/src/components/MessageBox/inbox.tsx) 是否因消息权限而挂载。通过已有跨节点变更机制传播，仅发送导航失效提示，不下发脚本或授权 |
| 通知与导航请求交错 | 先订阅再取快照。按 `contextVersion` 合并通知，读取中再次收到通知时标记待刷新，完成后补读一次。重连、窗口聚焦和恢复可见时核对快照。沿用 [ADR 0033](../adr/0033-refresh-menus-on-context-and-return-events.md)，不定时轮询菜单 |
| 升级或回退 | 同步更新 API、菜单和 UI 发布指针，回退也使用新修订号。当前路由仍有效时重挂新版本，变更前提示未保存草稿，禁止自动重放写操作。未变页面不重挂 |
| 停用、撤权、登出、切换租户 | 服务端先拒绝后续无权请求。前端移除失效菜单和路由，卸载组件、取消请求与订阅，移除样式，并在每个异步步骤后丢弃过期结果。无效页面退至仍有权的入口。前端断线期间不承诺即时消除已显示内容 |

同一页面会话内按模块摘要复用已验证的无状态工厂，每次创建实例仍需当前页面资格和生效版本。导入后释放模块的对象 URL，卸载后释放 CSS 的对象 URL。浏览器的 [ES 模块缓存](https://developer.mozilla.org/en-US/docs/Web/JavaScript/Reference/Operators/import) 无法手动清空，停用保证中止挂载和业务访问，不能承诺立即回收全部代码内存。

这一设计调整了 [ADR 0026](../adr/0026-use-versioned-route-menu-manifest.md) 对本地组件来源的限定。宿主仍独占路由解析权，管理端菜单元数据不能指定任意脚本，受信任插件可提供新的页面实现。变更边界见 [ADR 0062 提案](../adr/0062-install-plugin-pages-with-bundles.md)。

## 6. 后端接口如何接入

**路由由宿主限定。** 新增专用 `PluginHandlerMapping`，只处理下列前缀中的精确模板。插件 ID 在安装时写为固定路径段。与原生路由、其他插件或同一方法的等价模板冲突时拒绝登记，保留宿主管理接口。首版只开放声明过的 JSON 操作，未声明的 HEAD、方法覆盖、通配匹配和其他 HTTP 方法不得执行处理器。

| 域 | 路径示例 | 域来源 |
| --- | --- | --- |
| 租户 | `GET /api/v1/enterprises/{enterpriseId}/plugins/asset-ledger/assets/{id}` | 兼容路径段传 `tenantId`，按 [ADR 0056](../adr/0056-separate-customers-tenants-and-enterprises.md) 核对请求头、活动租户和成员状态，冲突拒绝 |
| 平台 | `GET /api/v1/platform/plugins/usage-report/api/reports` | 仅声明 PLATFORM 的插件可用，按平台身份和权限判定 |

**每个操作独立授权。** 目录贡献者输出业务接口描述，运行时适配器的 `mappings()` 返回持久目录，`match()` 只匹配宿主分派处理器和完整映射。统一使用 `application=application`、`source=OSGI`，保留方法、路径、所有匹配条件、域和处理器来源。处理器身份含受信任发布者、插件 ID、操作 ID、实现类及稳定方法签名。改变实现身份、域、方法、模板、条件或扩大数据操作产生新资源，默认拒绝。单纯版本变化不复制或重建授权。

### 一次请求的执行顺序

1. Spring Security 按真实映射进入 [ManagedRequestAuthorization](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/api/security/ManagedRequestAuthorization.java)，经 `registered` 和 `UnifiedAuthorizationService` 判定。检查当前数据库启停状态和节点版本。保留会话保护、Bearer 及 OAuth 委托上限，桌面专用令牌、服务客户端和未知委托不得自动取得新入口。首版仅接入 MANAGED 域的已授权访问。
2. [宿主映射](https://docs.spring.io/spring-framework/docs/7.0.x/javadoc-api/org/springframework/web/servlet/handler/AbstractHandlerMapping.html) 返回固定的宿主 `HandlerMethod`，保留 `/api/**` 的 `InterfaceResourceBindingGuard`。在 `finalExtension` 校验同一资源及授权，并额外比对域、路由、版本和本地服务。校验到实际调用间若版本切换，拒绝本次调用。不得回退到通用控制器或只按登录放行。
3. 对固定 MVC 管理接口继续用 `@Field`、`@FieldList` 和具名 Style。动态操作共用一个宿主方法，现有 [FieldValidationInterceptor](../../summer-mvc/src/main/java/com/abluepoint/summer/mvc/interceptor/FieldValidationInterceptor.java) 无法从方法注解区分各操作。抽取其字段校验逻辑，让注解和插件声明编译成同一契约。宿主补齐租户路径字段，安装时核验 Style 与模板变量，请求时执行来源推断、必填、可空、未知字段和多来源冲突检查。跨字段、权限、幂等、状态和并发版本校验留在业务层。
4. 按操作授予最小的 `PluginAccess`，例如 `detail` 只可读取授权范围内的单条资产，`rename` 只可修改该条的名称。调用平台参数、字典、文件时通过宿主适配器重新检查来源权限和范围，复用 `PublishedParameterReader`、`PublishedDictionaryReader` 和现有文件授权入口。禁止依靠插件接口授权直接读取宿主表。
5. 服务返回宿主可复制的业务值，MVC 按 [ADR 0052](../adr/0052-use-top-level-response-code.md) 统一包装一次。保留请求编号、返回码、操作日志和错误脱敏。写后失败须使异常穿过事务边界，不能仅返回失败对象。

**多节点扫描是关键约束。** [ManagedInterfaceResources](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/infrastructure/permission/ManagedInterfaceResources.java) 在 `registered()` 中也会全量扫描，并停用未出现的资源。所有节点须从共享的已登记声明生成相同映射，包含已停用但未退役的端点。本机未就绪只拒绝本机调用。读取共享声明失败时中止扫描事务，禁止返回空集。上线顺序为先让所有扫描节点识别新来源，再开放首次登记。资源目录和实际可调用状态分开，停用后重新启用仍保留资源 ID 和已撤销授权的结果。

## 7. 数据库隔离

### 分清三类数据

| 数据 | 存放位置 | 谁可以访问 |
| --- | --- | --- |
| 插件状态、版本、菜单、接口身份、授权、审计和缓存版本 | 现有管理库 | 宿主管理服务 |
| 字典、参数、文件、客户等宿主业务数据 | 原业务表或文件存储库 | 宿主按原接口资格和记录范围返回最小投影 |
| 插件资产、单据及其明细 | 宿主按应用分配共享库前缀或独立 schema | 宿主按已核验的安装归属、数据操作和作用域执行 |

**当前实现。** [ADR 0067](../adr/0067-plugin-data-source-isolation.md) 明确宿主通过 `pluginId` 绑定受控数据源，应用的表前缀或独立 schema 由管理员在「插件管理 → 数据源管理」保存，见 [ADR 0068](../adr/0068-manage-plugin-data-sources.md)。插件以逻辑表名执行参数化单表操作，禁止从请求拼接库表名。详见[可运行的资产台账](../guides/examples/plugin-data/README.md)。只读宿主数据的插件无需私有库。租户共享该插件的物理表，所有租户表必须有非空 `tenant_id`。平台数据与租户数据分表，禁止使用空租户或默认租户表示平台。

- 插件提交逻辑资源名和结构化操作。宿主在安装时核验表、列、类型、唯一键和操作白名单，执行时从受控映射取得全限定表名，绑定所有值。Spring 插件可注入受控 `DataSource` 和 Spring JDBC 组件。宿主连接池、`EntityManager`、`JpaQueries`、任意 SQL 与通用跨库查询未开放。禁止跨插件外键、视图和联表，关联宿主对象只保存稳定引用，再经授权服务读取。
- 迁移账号仅对本插件库有必要的建表和变更权限。宿主运行账号对核准的插件业务表只授予必要 DML，不得迁移或修改授权。按 [MySQL 8.4 授权粒度](https://dev.mysql.com/doc/refman/8.4/en/grant.html) 核实实际授权，并验证对宿主库和兄弟库的迁移访问均被拒绝。无合格账号、库或授权时阻止安装，禁止自动使用管理库建表。
- **隔离上限。** 默认共享宿主运行账号和事务连接，宿主有能力访问多个插件库。隔离依赖受控数据入口和代码信任，不能声明为数据库账号级互斥。若要求数据库独立拒绝跨插件访问，应切到每插件专属运行账号、数据源及本库版本表。此模式须另行处理跨库授权竞争和审计投递，不能承诺跨连接原子提交。

### 资产台账的记录范围

[2.0.0 示例](../guides/examples/plugin-data/src/scoped/java/example/inventory/AssetRepository.java)使用 `asset(tenant_id, id, name, version, category, owner_id, department_id)`。宿主从已发布的声明取得范围列映射，按当前安装和逻辑表构造资源描述。实际权限来自当前 OSGI 接口关联的 DATA 权限。增删改查使用受控 JDBC，业务表和回执共用连接，提交后再向管理库投递审计。先前设想的编号列、明细和 JPA 写入流程不属于这一版。

#### 包含编号与明细的原方案

示例表 `asset(tenant_id, id, code, name, owner_id, department_id, version)` 使用主键 `(tenant_id, id)`、唯一约束 `(tenant_id, code)` 和索引 `(tenant_id, owner_id, id)`、`(tenant_id, department_id, id)`。明细外键 `(tenant_id, asset_id)` 指向同租户资产。宿主填入租户，拒绝客户端或插件改写。本人按负责人判定。

1. 宿主把逻辑资源登记为 `asset-ledger.asset`，核对域与允许操作。扩展 `DataResourceRegistry` 当前固定的资源集合和域判断，按已发布映射创建 `RegisteredScopeProjection`。复用 [DataReadService](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/application/data/DataReadService.java) 的实际接口与范围关联，禁止借用字典或参数的专用投影。
2. 列表、统计、总数和详情都先限制租户、业务条件与本操作范围，再排序分页。没有适用范围时列表为空、总数为零，单条采用不可见语义。创建要检查候选记录，变更归属要同时检查原记录与目标归属。
3. 写接口的插件服务先返回受限写入指令，例如 `rename` 仅包含名称和预期版本。目标 ID 取自已匹配的路径，宿主检查字段白名单并复制指令，随后由 [DataOperationExecutor](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/authorization/application/data/DataOperationExecutor.java) 控制事务。先锁平台授权域，再锁租户授权域，随后锁定插件登记行并复核启用修订、接口权限和更新范围。通过 [JpaQueries](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/persistence/JpaQueries.java) 执行宿主生成的条件 DML。插件不得提交过滤条件或自行开启新事务。

```sql
UPDATE sp01ab32cd.asset
SET name = :name, version = version + 1
WHERE tenant_id = :scopeTenant AND id = :id AND version = :expectedVersion
  AND owner_id = :scopeSubject
```

上例只展示本人范围。影响行数必须恰好为 1，失败后仅在同一授权范围内区分版本冲突与不可见。业务表、审计、幂等回执及缓存版本均采用同实例 InnoDB、同一事务管理器和同一物理写连接。实施必须验证 JPA 写入与缓存版本 JDBC 更新实际加入同一事务。持锁期间仅执行宿主已校验的写操作，禁止外部网络调用或等待插件回调。

### 迁移和恢复

当前实现支持建表前核验和显式初始化。数据资源第二版还支持对已有表做只读预检、添加可空列、补齐空值及负责人和部门。变更由宿主按核准的声明生成，禁止执行插件提供的任意 DDL。下述 Flyway 版本迁移为后续设计。

宿主元数据沿用管理服务 Flyway 增量迁移。插件迁移由宿主用独立 Flyway 配置指向该插件库，独立历史表、路径和校验和，只接受已审查的版本化 SQL。禁止将插件迁移目录加入宿主扫描路径。按安装标识串行执行，只有获得迁移资格的节点运行，其余节点核对结果。迁移前备份并验证可恢复性。

[MySQL 的常见 DDL 会隐式提交](https://dev.mysql.com/doc/refman/8.4/en/implicit-commit.html)。首版升级只允许旧版可继续使用的增量变更。迁移失败时记录实际完成步骤，保持停用，核对真实结构后修复或恢复备份。回退程序前校验数据库兼容范围。停用、卸载、升级均不自动删库，彻底删除数据需要单独授权和备份。

## 8. 缓存隔离

复用 [SummerCacheManager](../../summer-cache/src/main/java/com/abluepoint/summer/cache/SummerCacheManager.java)、`CacheScope`、`JdbcCacheVersions` 和现有 Redis 同步。宿主创建固定区域，按白名单将插件声明映射到区域，避免每安装一个插件都修改 Spring 配置。只有宿主提供 `PluginCache`，插件只见本次操作允许的逻辑缓存名和业务键。

| 维度 | 首版规则 |
| --- | --- |
| 应用与环境 | 沿用部署的独立 namespace，同一集群共享版本源 |
| 插件与版本 | 业务键用 `CacheScope.digest(pluginId, installId, epoch, cacheId, format, businessKey)`，采用长度编码避免分隔符碰撞。重装换安装标识，重新启用、升级和回退时递增 epoch |
| 租户公共数据 | `plugin-tenant` 区域用 TENANT + BOUNDED，只放同租户所有获准调用者可共享的不可变值。可见性随人变化的数据禁止放入 |
| 用户与范围 | `plugin-user` 区域用 USER + STRICT，绑定真实域、主体及适用组织。证明覆盖当前授权域、平台目录、角色、范围、委托、操作和数据版本。默认只留在 JVM |
| 序列化与容量 | 只缓存宿主定义的不可变投影，禁止 Bundle 对象、Entity、凭据、旧 ALLOW 和异常。宿主限制 TTL、单值大小、区域容量及单插件写入速率，超额直接回源 |

**明细读取。** `asset-ledger` 的 `detail` 先检查插件、接口与记录范围，从范围内读取当前版本，再用其构造证明。未命中时按同一范围和版本取正文，发生变化则丢弃并重新核验。用户 A 和 B 访问同一资产时证明和作用域独立。撤权后旧值即使命中也不可返回。首版列表不缓存，避免分页、排序和多条记录变更导致的失效遗漏。

**写入及故障。** 对租户公共键在同一写事务内调用 `evict(scope, region, key)`，推进管理库 `summer_cache_version`。成功提交后再更新本地版本、发布 Redis 事件并由后台补投。用户明细以新记录版本使所有用户的旧证明失效，不能只删除写入人的缓存。删除后重建不得复用旧记录身份和版本组合。Redis 故障时普通未命中回源，严格证明或权威授权不可用时拒绝访问。

**禁止跨插件清理。** 当前 `evictAll` 按区域和作用域失效，不含插件业务键，不能向插件开放。按插件全量失效用持久 epoch 递增，旧值自然过期。共享 Redis 不提供实例级内存隔离。独占要求可另配独立缓存管理器、namespace、版本存储及受限 Redis 身份，验收时覆盖版本、正文、锁和事件流。

## 9. 从 Feature 安装到业务启用

保留 `/api/v1/platform/plugins`、`:enable`、`:disable`、`:upgrade` 与 `/diagnostic`，增加 `:uninstall` 和 `/operations`。已安装列表保留 [PluginStatus](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/plugin/PluginModels.java) 原有四个状态。卸载回执和历史记录另用 `UNINSTALLED`。OSGi 插件的生命周期写操作带预期修订号和幂等键，重复请求只返回已记录结果。同一 ID、版本对应不同摘要时拒绝覆盖。所有插件共用上述 OSGi 生命周期。

| 拟议存储 | 关键约束 |
| --- | --- |
| 扩充 `summer_plugin` | 保留 `plugin_id` 主键、状态和修订。追加来源、安装标识、私有库映射、当前发布指针和缓存 epoch。来源固定为 `OSGI`，安装标识必填 |
| `summer_plugin_release` | 每个安装版本一条不可变发布记录。保存发布者、发布清单及摘要、根 Feature、主 Bundle、全部依赖的版本与制品引用、规范化声明、UI 资源索引与 SDK 兼容范围。保留历史版本用于回退 |
| `summer_plugin_operation` | 记录操作人、请求编号、幂等请求指纹、期望修订、目标版本、迁移、各节点装卸及发布阶段、失败分类。崩溃后按阶段核对再续办 |
| `summer_plugin_node` | 按安装标识和稳定节点 ID 记录实际 Feature 版本、制品清单摘要、修订、服务就绪状态、活动调用数、心跳与诊断。本地 Bundle 数字 ID 不作持久身份 |

### 9.1 平台操作与节点动作

| 平台操作 | Summer 的发布条件 | 每个节点的动作 |
| --- | --- | --- |
| 登记 | 核验发布者、签名或受控清单、全部制品、SPI、UI SDK、声明和依赖。通过后首次登记为 `REGISTERED`，版本不兼容为 `INCOMPATIBLE`。候选预检失败保留原版 | 未核验前不执行插件代码。校验本地仓库，检查与已装 Feature、Bundle、包提供者的冲突 |
| 准备和发布 | 业务入口保持关闭。迁移只执行一次。所有目标节点自检通过后，合并菜单、切换声明和 UI 资源索引、递增修订并写审计和事件。保留 `REGISTERED` 或 `DISABLED` | 按第 4 节安装根 Feature。核对各 Bundle 身份、版本、包提供者、主 Bundle 服务和页面摘要，执行无副作用的实际调用。保存持久声明后释放临时装配 |
| 启用 | 校验目录和路由，等待所有承载流量的目标节点确认同一发布清单摘要，按预期修订提交 `ENABLED` 并通知刷新。默认不向任何角色授权 | 重新装配指定版本并自检，准备本地处理器快照。只接受权威状态已启用且发布修订与本地一致的调用 |
| 停用 | 先提交 `DISABLED`，阻断新请求。保留发布记录、菜单布局、接口身份、授权和业务数据 | 等待旧调用排空，解绑路由并释放扩展点句柄。调用 `uninstallFeature(name, version)`，只撤销本插件的根 Feature 请求 |
| 平台卸载 | 仅在未启用且清理完成时允许。撤下菜单、退役接口、记录 `UNINSTALLED`。保留发布者、版本、历史修订和业务数据 | 不再装配此安装。重装时分配新安装标识并递增修订，退役接口不复用旧授权 |
| 升级或回退 | 预检后进入短暂维护窗口，停用旧版，再按准备和发布流程切换。新版本保持 `DISABLED`，等待显式启用。回退须确认数据库兼容，同样生成新修订和新缓存 epoch | 排空后卸载原根 Feature，再安装目标版本。同步核对 Java 服务、页面与样式，禁止就地替换 JAR。退役接口不复用旧资源授权 |

发布时按统一锁序更新管理库，在提交后执行接口扫描和绑定检查。扫描使用独立事务，失败时保持关闭并重试。平台可在现有权限管理中配置关联。停用时已持有写锁的事务先完成，后续写入取得锁后复核状态，读请求返回前复核修订。排空超时保持关闭并报告未释放的节点，禁止强制换版。**卸载节点上的 Feature 不会删除平台登记、插件库或历史制品。**

### 9.2 共享依赖如何退出

资产台账和资产报表都依赖 `summer-shared-asset-api/1.0.0`。停用台账只调用 `uninstallFeature("summer-plugin-asset-ledger", "1.0.0")`。由 Features Core 根据剩余根 Feature 重新解析，报表仍须能调用共享库。最后一个引用退出后，核实共享 Bundle 已释放。仅在仓库不再被使用时调用 `removeRepository(uri, false)`。不得遍历台账的依赖清单逐个卸载 Bundle。

首版只允许共享依赖复用同一已审核版本。若候选要求冲突版本、替换现有包提供者或刷新仍在提供服务的其他插件，预检拒绝并列出受影响的插件，保留原版本。涉及同一共享库的变更按依赖关系串行安排，执行前重新核对当前装配。授权、数据库和缓存仍按插件归属隔离，共用代码不产生跨插件访问资格。

### 9.3 失败处理和重启恢复

- **装配与数据库分别恢复。** 不在数据库事务内等待 Karaf 装卸。任一节点失败时禁止启用，记录已完成的迁移和各节点实际状态，按操作记录释放本次新增的根 Feature 和无引用仓库。部分失败先核对真实依赖和服务，再重试或补偿。程序回退不能撤销已提交的 DDL。
- **以管理库为准。** 首版每次进程启动使用新的 Felix 存储与 Karaf 运行数据目录，复用经过重新核验的不可变制品。按管理库中已启用的根 Feature 和未完成操作恢复，避免旧节点缓存自动启动已停用代码。停用插件只恢复持久目录，准备阶段的临时安装不得自行转为启用。丢事件或版本不一致时拒绝本机调用，核对并恢复后再接流量。
- **服务失效。** 主 Bundle 服务意外注销时立即撤下对应本地入口。FeaturesService 不可用时暂停装卸，恢复后先核对实际状态。沿用诊断页和 `RuntimeReleaseChecks`，分开展示全局期望状态、节点实际 Feature 和 Bundle 版本、摘要、迁移结果、缺失服务、依赖冲突与授权待配置项。日志关联插件、版本、操作、域与请求编号，不记录令牌、业务正文或连接凭据。

## 10. 落地顺序与验收

| 顺序 | 交付与验证标准 |
| --- | --- |
| 1. 嵌入与兼容 | 跑通 `verifyModuleBoundaries`。在 Java 21 的开发启动和实际 Boot JAR 中验证 Felix、Config Admin、Features Core、JAXB、日志桥接与共享 SPI 类型。断开外部仓库仍能装卸本地 Feature，无额外管理端口。验证 OSGi 生命周期、非审核制品拒绝、租户隔离和 UI 竞态 |
| 2. 依赖与制品 | 用第 4 节的两组根 Feature 验证共享库保留和释放，检查实际包提供者与方法调用。覆盖缺包、版本冲突、同版本换包、路径越界、仓库篡改、基础服务中断。任一候选失败不得破坏在用插件 |
| 3. 菜单与接口 | 先发布一次宿主，再安装含全新交互组件的插件。两个已登录浏览器均应自动更新导航，宿主静态文件摘要不变。从租户菜单进入列表，刷新后重开详情并改名。验证无菜单有接口、有菜单无接口、无数据范围及已撤权 |
| 4. 隔离 | 两插件、两租户、同一账号和不同账号复用相同记录 ID 与缓存名。核对总数、详情、条件更新、外键、伪造租户和跨库访问。任一越界操作不能读到数据或影响行数 |
| 5. 事务与缓存 | 注入业务写后失败，核对记录、幂等回执、成功审计及版本一起回滚。两节点温缓存下测试修改、撤权、Redis 失联和事件重放。停用一个插件不得改变另一插件的缓存命中和版本 |
| 6. 运维 | 重复启停、并发变更共享依赖、升级缺包、迁移中断、服务注销、单节点离线后重扫、回退和旧请求排空。分别在装配和发布中途重启，核对已停用版本未启动、节点恢复、资源 ID、已撤销绑定、旧加载器引用与线程数量 |
| 7. 新扩展点 | 用测试扩展点验证注册、主版本不兼容、重复贡献、准备失败的反向清理和热停用，确认安装流程和已发布插件无需逐个修改 |
| 8. UI 异常与升级 | 测试仅改 UI、旧页面提交、SDK 不兼容、资源缺失、摘要错误、CSP 拒绝、切换租户迟到响应、断线重连和撤权。验证旧样式清除、订阅取消、其他页面草稿未受影响及无定时菜单请求 |

### 10.1 Felix + Karaf Features Core 装卸验证（2026-12-19）

Temurin 21.0.12 普通类路径下，使用第 1 节的三个运行时组件。取第 4 节两份 XML，仅替换本地制品根目录，另按台账示例生成报表仓库。三份 XML 均通过随包 XSD 校验。三个测试 Bundle 只实现共享 Java 方法及两个调用方。用指定名称与版本装卸根 Feature，逐步检查活动 Bundle 和方法返回值。

| 操作 | 剩余业务 Bundle | 实际调用 |
| --- | --- | --- |
| 安装资产台账 | 共享库、台账 | 台账调用共享库成功 |
| 安装资产报表 | 共享库、台账、报表 | 台账与报表均调用成功 |
| 卸载台账并移除其仓库 | 共享库、报表 | 报表仍能调用共享库 |
| 卸载报表并移除其仓库 | 无 | 共享库随最后一个引用释放 |

另一次试验在相同 `file:` URI 覆盖同版本 JAR 后，Karaf 复用了 `data/tmp` 中的旧内容，Bundle 显示 `ACTIVE`，实际调用却出现 `ClassNotFoundException`。因此须使用不可变路径并验证实际调用。上述结果仅覆盖独立 JVM 的装配过程，尚未验证完整管理服务、跨节点恢复、升级补偿或真实业务流量。

### 10.2 既有 Bundle 与页面加载验证（2026-12-19）

这组早期样例未加载 Features Core。在 Temurin 21.0.12 下分别加载 [Felix 8.1.0](https://felix.apache.org/documentation/downloads.html) 和 [Equinox 3.25.0](https://repo.maven.apache.org/maven2/org/eclipse/platform/org.eclipse.osgi/3.25.0/)。两者使用同一个测试 Bundle，分别走普通 classpath 和使用现有管理服务 JAR 中 Spring Boot 4.0.7 `JarLauncher` 的最小嵌套 JAR。共享 SPI 通过系统包导出，并设置 `org.osgi.framework.bundle.parent=framework`。

| 实测项目 | 结果 |
| --- | --- |
| 2 种运行时 × 2 种启动方式 | 四组均通过安装、共享 SPI 类型、服务发现、停用后服务消失、1.0.0 → 2.0.0 → 1.0.0、卸载和关闭。两种运行时读取的同版 JS 与 CSS 摘要一致 |
| 浏览器加载 | 用现有 Vite 2.6.14、React 17.0.2、Arco 2.66.16 和项目的菜单解析、刷新函数构建一次最小宿主。Chrome 157 中通过模拟 HTTP 响应交付 Bundle 实际读出的 JS 与 CSS。新菜单在注入前被过滤，注入后可打开，点击按钮可更新状态。无整页刷新完成升级、回退和停用，组件挂载和清理各 3 次 |
| 失败与竞争 | 模拟资源摘要不符时拒绝挂载，切换上下文后到达的样式没有重新挂载旧页面。测试页显式允许模块和样式使用 Blob URL |

以上验证了加载机制。未启动完整管理服务，未接入真实身份、租户菜单、跨节点通知和生产 CSP。实施仍需验证实际宿主构建、资源读取授权、接口二次授权和跨库事务回滚。


### 10.3 本地真实租户验收（2026-12-20）

用现用启动器、管理服务、Vite 和 MySQL 开发库，登录企业租户，在两个已登录的 Chrome 页面验收 `echo-demo`。插件通过平台登记接口安装。登记时平台清单从 65 升至 66，保留原有 103 项并增加「插件联调」。平台原有工作区目录保持停用。验证过程没有发布宿主前端新版本。

| 操作 | 本机结果 |
| --- | --- |
| 登记未启用，随后启用并授予菜单 | 未启用时无入口。启用后两个窗口自动出现菜单，实际点击进入，主包模块和样式均返回 200 |
| 仅授予菜单，随后授予调用权限 | 按钮调用先返回 403，再返回 200 与业务码 10000。回显请求编号与响应一致，刷新页面仍能调用 |
| 仅保留接口授权 | 两个窗口自动卸载页面、移除样式并转至仍有权的入口。脚本返回 403，直接调用接口仍返回 200 |
| 伪造租户头、切换到未授权租户、重新启用后请求旧修订 | 页面与接口均返回 403 |
| 撤销调用授权、停用 | 接口返回 403。示例最终处于 DISABLED，修订为 5。恢复测试前的两个角色权限集合并移除临时权限，保留登记、目录与审计记录 |

本次真实业务请求验证的是企业租户 GET 操作。写操作、生产 CSP 和跨节点切换没有在该环境验收。前述最小样例的限制仅适用于各自的验证轮次。
