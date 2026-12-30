# Summer OSGi 插件开发 SOP

适用于 Summer 单节点管理服务，按 2026-12-30 的工作树核对。运行时为 Apache Felix 8.1.0 和 Karaf Features Core 4.5.0。读者包括插件开发者、平台管理员和验收人员。

**交付目标**　用一个 Bundle 交付 Java 服务、菜单、页面和样式。授权用户在「插件问候」输入 `Summer`，点击「获取问候」后看到“你好，Summer！”。撤销接口权限后页面仍能打开，调用被拒绝。新增兼容页面无需重新构建 Summer UI。

| 你现在要做什么 | 从哪里开始 |
| --- | --- |
| 插件要存储业务数据 | 参考[资产台账](./examples/plugin-data/README.md)声明逻辑表，在仓储中注入 `DataSource` 或 Spring JDBC，在「插件管理 → 数据源管理」选择应用表前缀或独立 Schema |
| 从平台读取已发布的配置 | 参考[配置读取](./summer-plugin.md#已发布配置)，按操作声明字典及非敏感整数键，核对调用者的原配置读取资格 |
| 需要负责人和部门范围 | 构建[范围版台账](./examples/plugin-data/README.md#范围版资产台账)，升级前核验原记录归属，再关联接口及数据范围权限 |
| 用 Spring MVC 开发新插件 | 先按[Spring 控制器示例](./examples/hello-spring/README.md)构建 `hello-spring`。接口由注解生成，直接参照本文第 6～10 步审核、安装和授权，使用 Spring 示例自己的标识 |
| 维护已有 PluginEndpoint 插件 | 从第 1 步运行[原始 SPI 示例](./examples/hello-summer/)，再按第 2～4 步改成自己的业务 |
| 已拿到插件包 | 从第 6 步上传主包查看内容。需要新增审核项时，按第 5 步核对发布清单及摘要 |
| 只需熟悉本机管理界面 | 若已配置 `management-check` 的 1.0.0 和 2.0.0，从第 6 步的安装环节开始。第 7 步按下表替换标识 |
| 升级、回退或排错 | 查看第 8～10 步及[管理 API](./summer-plugin.md#管理-api) |

> 第 1～5 步演示手写 `PluginEndpoint` 的 `hello-summer`，与本机现成的 `management-check`、仓库自检生成的 `echo-demo` 分别登记。三者的插件 ID、菜单、接口和摘要不可混用。示例构建仅生成送审文件，不写入运行中的服务。

| 演练项 | 本文开发示例 | 已配置的本机示例 |
| --- | --- | --- |
| 插件 ID 与主 Bundle | `hello-summer` · `example.hello.summer` | `management-check` · `example.echo` |
| 菜单名称与标识 | 插件问候 · `plugins/hello-summer/greeting` | 插件管理验收 · `plugins/management-check/demo` |
| 租户 GET 接口后缀 | `/plugins/hello-summer/greet?name=Summer` | `/plugins/management-check/echo` |
| 页面验收 | 点「获取问候」，看到问候语 | 点「调用插件接口」，看到调用成功和请求编号 |

## 1. 准备并跑通样例

**开发者执行。** 准备 JDK 21 和仓库内的 Gradle Wrapper。构建管理服务还需要 Rust、Cargo 和项目依赖。已有匹配的管理服务 Boot JAR 时可直接复用。浏览器联调使用带有插件页面宿主的 Summer UI、有效的登录账号和测试租户。

在 Summer 仓库根目录执行。代码块按 Bash 或 zsh 编写。先用 `java -version` 检查当前终端，若仍是旧版，将 `JAVA_HOME` 指向 JDK 21 并把 `$JAVA_HOME/bin` 放到 `PATH` 首位。

```bash
java -version
./gradlew --version
./gradlew :summer-manage-server:bootJar
PLUGIN_DIR=docs/guides/examples/hello-summer
./gradlew -p "$PLUGIN_DIR" verifyPlugin
```

检查控制台末尾的 `PASS`、两种摘要及 `Review files` 输出。应看到以下结果。

```text
PASS  hello-summer 1.0.0  ACTIVE -> 你好，Summer！ -> unloaded
BUILD SUCCESSFUL
```

[自检程序](./examples/hello-summer/src/probe/java/example/check/VerifyPlugin.java)使用真实 Felix 和 Karaf 装配本地代码、调用服务、读取页面模块与样式、释放 Bundle。它不启动第二个管理服务，也不会为账号授权。浏览器和权限验收见第 7、8 步。

**适用边界**　当前支持 `summer.http.endpoint@1`、`summer.ui.menu@1`。Spring 插件可用 `summer.data.resource@1` 或 `summer.data.resource@2` 访问已声明的业务表，按 `summer.configuration.read@1` 注入只读配置接口。Java 代码与宿主共用 JVM，页面与宿主同源，只对已审查源码执行自检和安装。动态分派器目前拒绝 `PluginAccess.read`。数据资源第二版支持受控增列与回填、本人和部门范围以及幂等写入。通用脚本迁移、缓存隔离和多节点发布仍需单独评审。

## 2. 确定身份、授权域和资源

开发前把下表中的示例值换成自己的约定。先确定哪些标识需要跨版本保持一致，再写代码。

| 对象 | 问候示例 | 修改位置或约束 |
| --- | --- | --- |
| 发布者 | `example` | 构建脚本的 `publisher`。同一插件 ID 固定发布者 |
| 插件 ID | `hello-summer` | 工程名和插件声明相同。小写字母开头，3～120 位，仅小写字母、数字及短横线 |
| 主 Bundle | `example.hello.summer` | OSGi 符号名。与其他插件使用不同名称 |
| 发布版本 | `1.0.0` | 与 `Bundle-Version` 一致。支持三段数字和可选的点分限定符，如 `1.1.0.rc1` |
| 授权域 | `TENANT` | 企业租户示例。平台功能用 `PLATFORM`。跨域迁移需换插件 ID |
| 操作 ID | `greet` | 服务注册、HTTP 声明、页面操作列表和 `api.call` 四处一致 |
| 页面 ID | `greeting` | 生成菜单标识 `plugins/hello-summer/greeting`，完整标识最长 160 字符 |
| 客户端 | `web` | 设置侧栏。选 `web-business` 则进入顶部业务菜单。位置不决定权限 |

操作和页面 ID 均以英文字母开头，可含字母、数字、下划线、短横线，最长 80 字符。版本发布后，同一插件 ID 与版本只能对应同一份制品。即便只改了 CSS，也要使用新版本送审。

## 3. 实现 Java 服务与 HTTP 契约

### 3.1 复制工程，调整构建

复制[示例目录](./examples/hello-summer/)，只保留 `settings.gradle.kts`、`build.gradle.kts` 和 `src/`。独立工程可用 `-PhostJar` 指定本地管理服务 JAR，无需在 Summer 根工程登记子模块。

```bash
# 在 Summer 仓库根目录执行。复制到其他位置后修改下一行
PLUGIN_DIR=docs/guides/examples/hello-summer
./gradlew -p "$PLUGIN_DIR" verifyPlugin \
  -PhostJar="$PWD/summer-manage-server/build/libs/summer-manage-server.jar"
```

1. 在 [settings.gradle.kts](./examples/hello-summer/settings.gradle.kts) 设置插件 ID。在 [build.gradle.kts](./examples/hello-summer/build.gradle.kts) 设置发布者、Bundle 符号名、激活器全限定名和可选的名称、供应商、描述。
2. 只把业务类与声明、页面、样式打入主包。示例从同一宿主 JAR 提取编译依赖，使用 `compileOnly`。不得把 Summer SPI 或 `org.osgi.*` 类复制进 Bundle。
3. 核对生成的 `META-INF/MANIFEST.MF`。保留 `Bundle-ManifestVersion: 2`，导入 `org.osgi.framework` 和 `com.abluepoint.summer.plugin.spi;version="[1,2)"`。有更多依赖时可用 bnd 生成清单，逐项复核导入包及其提供者。宿主拒绝 `DynamicImport-Package`、`Fragment-Host` 和 `Require-Bundle`。

### 3.2 注册操作

打开 [GreetingEndpoint.java](./examples/hello-summer/src/main/java/example/greeting/GreetingEndpoint.java)，按以下顺序替换业务逻辑。

1. 在 `BundleActivator.start` 为每个操作注册一个 `PluginEndpoint` 服务，属性 `summer.endpoint.id` 使用操作 ID。服务实现类放在主 Bundle 内。
2. `verify()` 只检查依赖和就绪条件。安装预检、启用和恢复时可能多次调用，避免写业务数据或发送通知。
3. `invoke(request, access)` 从 `request.fields()` 读取宿主已校验的字段，按需使用 `request.requestId()` 关联诊断。示例读取 `name`，返回 `new PluginResult(Map.of("message", "你好，" + name.strip() + "！"))`。
4. 在 `stop` 注销服务，释放自有线程、连接及监听器。禁止跨请求保存 `PluginAccess`。返回值采用字符串键的 Map、List 及[支持的简单值](../../summer-plugin/src/main/java/com/abluepoint/summer/plugin/spi/PluginResult.java)，不要返回 JPA 实体或插件自定义类。

### 3.3 声明字段

在 [META-INF/summer-plugin.json](./examples/hello-summer/src/main/resources/META-INF/summer-plugin.json) 的 `extensions` 下声明操作。下列片段对应 `summer.http.endpoint@1` 数组的一项。

```json
{
  "id": "greet",
  "method": "GET",
  "path": "/greet",
  "fields": [{ "param": "name", "style": "pluginName", "required": true }]
}
```

宿主会拼接域和插件前缀。示例生成 `GET /api/v1/enterprises/{enterpriseId}/plugins/hello-summer/greet?name=Summer`。平台域前缀为 `/api/v1/platform/plugins/{pluginId}`。

| 具名 Style | 合法输入 |
| --- | --- |
| `pluginName` | 非空白文本，最长 120 字符 |
| `pluginRecordId` | 1～64 位字母、数字、下划线或短横线 |
| `pluginPage` / `pluginSize` | 页码为非负整数，从 0 开始。每页 1～100 条 |
| `pluginVersion` | 正长整数，用于业务记录版本 |
| `requestTextStyle` | 普通字符串 |

- 方法支持 GET、POST、PUT、PATCH、DELETE。非 GET 操作需要 JSON 正文时，声明 `"consumes": "application/json"`。同一方法的路由不能重叠。
- 如使用 `/items/{id}`，在 `fields` 中也要声明 `id`。路径变量必填且不可空。普通字段默认必填、不可为 null，可按需设置 `required` 与 `nullable`。同名字段只从一处传入。
- 保留 `enterpriseId`、`tenantId`、`pluginId`、`installId`、`revision` 给宿主。字段能力以[允许清单](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/resource/PluginPublications.java)和[Style 定义](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/validation/RequestFieldStyles.java)为准。

## 4. 让页面随插件安装

1. 在同一份 JSON 中设置 `spiRange`。交付 UI 时同时设置 `uiSdkRange`，并在 `summer.ui.menu@1` 内声明菜单。当前两种兼容范围都需包含 `1.0.0`，SPI 范围还需与主包的导入范围一致。
2. 菜单设置 `id=greeting`、`titleKey=插件问候`、`clientCode=web`。页面设置 `kind=react-esm.v1`、`module=ui/greeting.mjs`、`style=ui/greeting.css` 和 `endpoints=["greet"]`。操作必须先在 HTTP 列表声明。只交付接口时可省略菜单、UI SDK 范围和页面文件。
3. [页面模块](./examples/hello-summer/src/main/resources/ui/greeting.mjs)导出 `createPage({ React, ui })`，返回接收 `{ api }` 的 React 组件。复用宿主的 `Button`、`Card`、`Input`、`Space`、`Table`、`Typography`。调用时写 `await api.call('greet', { query: { name: 'Summer' } })`，从返回值直接读 `message`。
4. `path`、`query`、`body` 分别传路径参数、查询参数、JSON 正文。宿主处理当前租户、授权头、安装标识、修订号与统一响应。不要在页面保存令牌、拼接宿主地址或自行轮询菜单。
5. 将页面构建成单文件 ES 模块，内部依赖打入该文件。[样式](./examples/hello-summer/src/main/resources/ui/greeting.css)限定在 `[data-plugin="hello-summer"]` 下。组件卸载时清理定时器、订阅及异步回调。声明文件最大 256 KiB，单个模块或样式最大 8 MiB，均不能为空。

**完成标志**　服务名、声明、菜单和页面四处使用同一操作 ID。宿主通过 [PluginPageHost](../../summer-ui/src/menu/PluginPageHost.tsx) 按当前安装标识和修订加载资源，插件无需改动宿主路由表。

## 5. 打包、自检并交付审核

**开发者执行。** 修改业务后，同步调整 [VerifyPlugin.java](./examples/hello-summer/src/probe/java/example/check/VerifyPlugin.java) 中的授权域、操作、输入、预期输出及资源断言。示例只处理一个主 Bundle。多个操作要逐项验证，纯接口插件移除页面断言。

```bash
PLUGIN_DIR=docs/guides/examples/hello-summer
# 假设目标清单已有 [0] 和 [1]，新版本从 [2] 开始
./gradlew -p "$PLUGIN_DIR" verifyPlugin -PpluginVersion=1.0.0 -PcatalogIndex=2
jar tf "$PLUGIN_DIR/build/libs/hello-summer-1.0.0.jar"
```

检查 JAR 里的 `META-INF/MANIFEST.MF`、`META-INF/summer-plugin.json`、`example/greeting/GreetingEndpoint.class`、`ui/greeting.mjs`、`ui/greeting.css`。不得包含检查程序、宿主类或密钥。把控制台最后一次成功输出的 **Review files** 目录整体交给审核人。示例的输出位置是 `build/review/<版本>/<JAR 摘要>/`，以插件工程目录为起点。

| 送审文件 | 用途 |
| --- | --- |
| `<64 位摘要>.jar` | 主包。文件名取 JAR 字节的 SHA-256 小写十六进制值，配置项 `main.sha256` 使用相同值 |
| `release.txt` | [PluginRelease.canonical()](../../summer-plugin/src/main/java/com/abluepoint/summer/plugin/api/PluginRelease.java) 生成的完整清单。保留原顺序和行尾换行 |
| `registration.json` | 登记请求体。`artifactDigest` 取整份 `release.txt` 的 SHA-256，加 `sha256:` 前缀。也用于和安装弹窗核对 |
| `approved-entry.properties` | 服务端审核配置片段。只有审核通过后才能合入目标环境 |

在送审目录执行以下命令复核。第一行结果应等于 JAR 文件名去掉扩展名，第二行结果应等于登记请求的 `artifactDigest`。

```bash
shasum -a 256 ./*.jar
shasum -a 256 release.txt | awk '{print "sha256:" $1}'
cat registration.json
```

如有私有支持包或共享包，先逐件审查和计算摘要。扩展自检程序，按顺序传入 `support`，按共享标识传入 `shared`，并把全部依赖放入自检制品目录。用同一个 `PluginRelease` 生成清单与摘要。共享包须与节点上已用的同名共享依赖版本和内容一致，参考[共享依赖测试](../../summer-plugin/src/test/java/com/abluepoint/summer/plugin/PluginRuntimeTest.java)。

## 6. 加入审核清单并安装

**平台管理员执行。** 已审核的版本可直接从第 4 项开始。只有主包时也可以先上传核对内容，审核通过后才能安装。

1. 审查 Java、JS、样式和依赖。确认版本未被其他内容占用，保留上一版制品和审核项，以便回退。通用部署需显式引入 `summer-plugin-starter`，启用 `summer.plugin.enabled`，配置只读 `store` 与独立可写的 `work-directory`。配置示例见[接入指南](./summer-plugin.md#3-配置管理服务)。
2. 将依赖包放入只读 `store`，文件名为审核摘要加 `.jar`。主包可同样预置，也可在第 4 项上传，由服务端保存匹配审核清单的主包到持久化的 `work-directory/uploads/`。禁止使用符号链接或原地覆盖已发布文件。把配置片段合入现有 `summer.plugin.approved` 列表。示例默认生成索引 `[0]`。若已有 `[0]`、`[1]`，则指定 `-PcatalogIndex=2` 重新生成片段，六行使用同一空闲索引。保留原审核项。
3. 受控重启管理服务以读取新清单。重启前确认活动任务、配置备份和受影响的会话，升级管理库时另做数据库备份。重启后确认 `GET /api/v1/platform/plugins` 中的 `catalog.runtimeStatus` 为 `READY`，`catalog.approved` 中的 ID、发布者、版本和摘要均匹配。审核清单未变化时，已有版本间的切换无需重启。
4. 登录后进入「设置 → 平台与系统 → 插件管理 → 插件列表」(`/plugins`)，点击「安装插件」。点击「上传插件包」或拖入送审目录中的主 JAR（单个文件，最大 64 MB）。回显应有「问候示例」、`hello-summer`、`1.0.0`、主 Bundle `example.hello.summer`、租户域、菜单和接口。确认「已审核」和发布者 `example`，展开「兼容范围与文件摘要」，按第 5 步核对两种摘要，点击「安装」。未审核的包只允许预览。已安装的 ID 在列表中切换版本。
5. 安装后应为 `REGISTERED`。点「详情与诊断」，核对授权域、主 Bundle、版本、依赖、兼容范围、菜单和接口。预检完成后会释放临时装配，此时「当前节点未装载」符合预期。先配置业务权限，再启用。

**管理权限**　数据结构预检和业务审计重投需要单独绑定 `POST /api/v1/platform/plugins/{pluginId}:preflight` 和 `:retry-audit`。查看与诊断使用 `plugins-view`，上传预览、登记、启停与切换版本默认使用 `plugins-maintain`，卸载使用 `plugins-uninstall`。平台管理操作与插件业务访问分别授权。

## 7. 授权、启用并验证首个请求

以下按企业租户演练。选择测试成员及其有效角色，记录改前权限。平台插件改用平台角色和平台路径。

1. 平台管理员进入「设置 → 访问控制 → 权限管理」。选择已有权限组或点击「新建组」。点击「新建权限」，填写名称、稳定标识、所属组，访问方式选「授权访问」，状态选启用，点击「保存并配置资源」。
2. 按下表分别建立两项业务权限，方便独立验证。也可按业务职责将菜单和接口绑定在同一项权限上。

| 建议名称及稳定标识 | 资源与保存操作 |
| --- | --- |
| 打开插件问候 `hello-summer.page` | 「菜单资源」勾选「插件问候」`plugins/hello-summer/greeting`。核对上级，点击「保存菜单关联」，再确认权限修改 |
| 获取问候 `hello-summer.greet` | 「接口资源」搜索 `/plugins/hello-summer/greet`，核对来源 `OSGI`、方法 `GET`、租户路径。移到「已选接口」，确认保存 |

3. 在目标企业的「设置 → 企业管理 → 角色管理」打开角色的「配置权限」，首次联调勾选上述两项，保留其他已有勾选，点击「保存」并重开回读。确认测试成员确实拥有该角色。平台域改从「平台管理 → 平台角色管理」配置。
4. 回到「插件管理」点击「启用」并确认。列表应为 `ENABLED`，诊断通过，主 Bundle 状态为 `ACTIVE`。记录安装标识与修订号，节点临时 Bundle ID 仅用于诊断。
5. 以测试成员进入目标租户。默认设置菜单从「设置 → 应用与服务 → 插件问候」打开，若管理员已调整布局则按已发布位置进入。输入 `Summer`，点击「获取问候」。在开发者工具的网络面板核对请求与结果。

```text
页面    /plugins/hello-summer/greeting
请求    GET /api/v1/enterprises/{enterpriseId}/plugins/hello-summer/greet?name=Summer
结果    HTTP 200，code = 10000，data.message = 你好，Summer！
```

![问候示例的成功结果，使用管理服务测试响应在浏览器中回放](./examples/hello-summer/preview.png)

**请求边界**　租户页面由宿主发送 `X-Tenant-Id`，插件接口还携带 `X-Plugin-Install-Id` 和 `X-Plugin-Revision`。使用 Bearer 时，租户和平台的页面读取与 GET 分别要求 `enterprise.plugins.read` 和 `platform.plugins.read`，写操作分别要求 `enterprise.plugins.write` 和 `platform.plugins.write`。当前 Web 客户端默认申请租户读范围，新增租户写操作前需核查客户端登记、申请和实际令牌范围。

## 8. 执行验收矩阵

用同一测试租户逐行核对。更改角色后确认其他角色或用户组没有额外授予同一资源。切回页面或刷新导航后核对菜单，直接请求还需检查响应内容。

| 场景 | 预期结果 |
| --- | --- |
| 已安装、未启用 | 管理侧可查看属性，业务页面不出现 |
| 只授菜单并启用 | 页面可加载，点击后接口返回 403，页面提示没有调用权限 |
| 菜单与接口都授予 | 页面与样式加载正常，返回预期问候语 |
| 只授接口 | 业务菜单不可见，旧页面资源请求被拒。具有有效上下文和修订的授权接口请求仍可成功 |
| 字段非法 | 在授权的测试请求中遗漏 `name`、传空白、121 字符或额外字段，均返回 400 |
| 版本或租户不一致 | 使用旧修订或与路径不一致的租户头时，请求被拒 |
| 撤销接口授权 | 菜单资格不变，下次调用被拒。恢复授权后重新验证 |
| 停用 | 后续访问被阻断，已挂载页面及样式随导航失效卸载。清理完成后可换版或卸载 |

## 9. 升级、回退与卸载

1. **构建新版。** 更新代码和断言，再提高发布版本。以下命令生成示例的下一版本，使用前按目标清单选择空闲索引。

   ```bash
   ./gradlew -p docs/guides/examples/hello-summer verifyPlugin -PpluginVersion=1.1.0 -PcatalogIndex=3
   ```

2. **升级。** 按第 5、6 步送审并保留两版。停用旧版，若出现「等待清理」先重试清理。选择「切换版本 → 1.1.0 → 升级」。切换成功应为 `DISABLED`。检查接口身份及授权，再手动启用，重复第 8 步。修改处理器类、操作 ID、方法、路径或匹配条件时，复核新接口资源绑定。
   对数据资源第二版，还需核对[结构预检](./summer-plugin.md#业务表升级与写入)展示的位置、列、回填行数和旧记录归属。更换版本、解除绑定或卸载前，在「详情与诊断」处理待投递的业务审计。确认重试只投递事件，不再执行业务写入。
3. **回退。** 新版验收不通过时先停用，选择「切换版本 → 1.0.0 → 回退」，确认后重新启用。修订号继续增长，旧请求不能复用。回退只切换代码与页面版本，不恢复历史业务数据。
4. **卸载。** 先移出挂在该插件菜单下的其他页面。停用并完成清理，再「卸载」。核对已安装列表、菜单、旧页面资源和接口均已退出使用。在「操作记录 → 版本详情」核对历史版本及请求编号。重装会更换安装标识，重新核对菜单及新接口授权。
5. **收尾。** 恢复测试前的角色配置，仅清理本次新增的测试关联。保留发布制品和操作记录。通过 API 操作时，每次变更携带 `Idempotency-Key` 和带双引号的 `If-Match`。首次安装或重装用 `"0"`，其他操作用当前修订。同一请求结果未知时先查记录，确需重试则复用原键、原修订和原正文。

## 10. 排错与交接

| 现象 | 优先检查 |
| --- | --- |
| 编译找不到 SPI 或 OSGi 包 | 核对 JDK 21、宿主 JAR 路径和 `build/host-api/BOOT-INF/lib`。切换宿主后只清理示例的 `build/` 再构建 |
| 无安装按钮或按钮不可用 | 核对平台 `plugins.inspect` 与 `plugins.register` 两项操作资格、运行时是否 `READY`。已安装的版本从「切换版本」进入 |
| 无法解析插件包 | 上传未经解压的主 JAR，检查两份清单、SPI 导入、页面资源与声明的操作 ID |
| 回显「不在审核清单」 | 核对环境、插件 ID、主 Bundle 符号名、版本和 JAR 摘要。审核配置改动需重新加载服务。改名不会改变摘要 |
| 409，`32102` 或 `32103` | 前者核对发布者、版本和两种摘要。后者核对运行时、JAR 文件名、Bundle 头、SPI 导入、服务注册、页面文件及共享依赖 |
| 版本冲突或切换被拒 | 刷新当前修订，检查是否仍启用、等待清理或同版本重包。菜单仍有其他子项时，先由管理员调整布局 |
| 已启用但找不到菜单 | 检查授权域、活动成员、角色、客户端、菜单及其上级启停。导航中应有 `pageEligible=true` 且 `navOnly=false` |
| 页面加载失败 | 核对 `module`、`style` 响应类型和摘要、浏览器安全上下文、Blob 加载策略、`createPage` 导出及静态导入残留。保留宿主校验 |
| 页面可见但接口 403 | 核对接口资源身份、角色、OAuth scope、租户头、安装标识和修订。检查是否调用了当前未开放的 `PluginAccess.read`。自有数据表使用 Spring 插件的受控数据源 |

**交接记录**　由开发者交制品，平台管理员登记配置与授权，验收人填写实测结果和未验证项。记录可附在对应的 GitHub Issue 中，避免附令牌、密码或含敏感信息的完整日志。

```text
插件 ID / 发布者 / 授权域 / 版本 / 源码提交
主 Bundle / 支持包与共享依赖 / 每个 JAR 的 SHA-256
发布清单摘要 / 上一可用版本 / 制品保存位置
菜单标识与客户端 / HTTP 方法和模板 / 权限与目标角色
环境 / 安装标识 / 修订号 / 关键请求编号
自检、允许与拒绝、升级与回退结果 / 未验证项 / 验收人和日期
```

### 仓库回归命令

按需从仓库根目录执行。以下检查使用仓库自带的测试包和测试身份。浏览器测试要求已安装 Summer UI 依赖及 Chrome，真实账号授权仍按第 8 步验收。

```bash
./gradlew verifyModuleBoundaries :summer-plugin:test :summer-plugin-autoconfigure:test
./gradlew :summer-manage-server:pluginBootCheck
./gradlew :summer-manage-server:test --tests '*OsgiPlugin*' --tests '*PluginLifecycleHttpTest' --tests '*PluginFailureHttpTest'
(cd summer-ui && node --test scripts/verify-plugin-pages.mjs)
```

参考 [插件接入与接口手册](./summer-plugin.md)、[扩展设计及能力边界](../specs/osgi-plugin-design.md)、[菜单客户端与分组](../adr/0065-manage-menu-clients-and-groups.md)。本 SOP 随 SPI、页面协议、审核清单或生命周期规则变更同步复核。
