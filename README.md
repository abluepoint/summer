# Summer 4

Summer 4 是企业应用基础框架，提供 Common、MVC、Data JPA、Security、Cache 和 Plugin 六类可复用能力，以 Gradle Kotlin DSL 构建，通过独立 Starter 接入。

框架、参考后端 `summer-manage-server` 和参考前端 `summer-ui` 各自承担独立职责。AICT IAM、BFF 和连接服务属于使用框架的产品应用。可[按主题查阅架构决策](docs/adr/README.md)，或从[整体架构](docs/architecture/整体架构.md)了解各层职责。

## 当前实现状态

- [OSGi 插件模块](docs/guides/summer-plugin.md)采用 Felix 与 Karaf Features Core，已接入单节点插件管理。通过 `summer-plugin-starter` 显式引入，默认关闭。插件 HTTP 操作统一按[Spring MVC 示例](docs/guides/examples/hello-spring/README.md)编写控制器、服务与事务。需要业务数据时可用[资产台账示例](docs/guides/examples/plugin-data/README.md)接入应用表前缀或独立 schema。明细缓存和附件操作见[2.1.0 示例](docs/guides/examples/plugin-data/README.md#明细与附件版-210)。管理员直接上传主 JAR，根据包内信息确认安装并单独启用。旧服务迁移与权限配置见[插件开发 SOP](docs/guides/summer-plugin-development-sop.md)。

- [Gradle 子项目](settings.gradle.kts)涵盖依赖平台、能力模块、自动配置、单项 Starter、聚合 Starter 和参考后端，分工见[框架与构建](docs/adr/README.md#框架与构建)。
- `summer-ui` 采用官方 Arco Design Pro React/Vite [v2.8.1 基线](summer-ui/BASELINE.md)，浏览器通过[公开客户端与 PKCE](docs/adr/README.md#认证与会话)登录。
- [Customer 资源](docs/adr/README.md#管理端与客户资源)通过不可变的 `username` 定位，`email` 用作联系方式。
- 工作区中的 AICT 业务实现目前仍位于 Sample；其迁出安排见 [迁移计划](docs/guides/summer4迁移计划.md)。

## 统一响应

当前源码使用顶层整数 `code`。`10000` 表示成功，`10003` 表示通用参数错误。失败详情在 `data.error`。响应、异常、事务和追踪规则见[统一响应与日志](docs/adr/README.md#统一响应与日志)。升级前请核对[迁移说明](docs/guides/exception-unification-migration.md)和[返回码对照表](docs/guides/return-codes.md)。

## 接入与构建

```kotlin
dependencies {
    implementation(platform("com.abluepoint.summer:summer-dependencies:1.1.46"))
    implementation("com.abluepoint.summer:summer-boot-starter")
}
```

也可只引入 `summer-common-starter`、`summer-mvc-starter`、`summer-data-jpa-starter`、`summer-security-starter` 或 `summer-cache-starter`。授权服务与资源保护需要显式启用，详见 [Starter 接入指南](docs/guides/Starter接入指南.md)。

仓库固定基线为 Java toolchain 21、Gradle 9.0.0、Spring Boot 4.0.7、Spring Cloud 2025.1.2、Spring Modulith 2.0.7。版本事实来源为 [版本目录](gradle/libs.versions.toml)、[Wrapper](gradle/wrapper/gradle-wrapper.properties) 和 [依赖平台](summer-dependencies/build.gradle.kts)，本次架构整理不升级依赖。

```bash
./gradlew check
./gradlew :summer-manage-server:bootJar
./gradlew :summer-manage-server:bootRun
```

构建参考后端需要 Rust 和 Cargo，Gradle 会从 [Summer Client](summer-client/README.md) 构建并嵌入本机文件辅助程序。跨平台打包需提供目标平台的辅助程序，详见下方部署指南。客户端、执行桥接和服务端文件访问均无需 Python。

后端用 Jib 构建 Java 镜像，前端用 NGINX Dockerfile 构建。两套镜像均支持 `linux/amd64` 和 `linux/arm64`。[容器镜像构建与部署](docs/guides/summer4-deployment-93.md#容器镜像)

完整验收需要可用的容器运行时和 PostgreSQL Testcontainers，执行结果必须核对是否跳过。Sample [运行配置](summer-manage-server/src/main/resources/application.yml)默认由 Flyway 管理 MySQL 结构。[测试配置](summer-manage-server/src/test/resources/application.yml)使用 H2 和 `create-drop`，仅连接可丢弃的测试数据库。演示凭据通过环境变量注入。前端使用 `summer-ui` 独立执行 Node/Vite 构建，Gradle 不构建前端，Sample JAR 不嵌入前端产物。

## 文档入口

| 文档 | 用途 |
| --- | --- |
| [CONTEXT](CONTEXT.md) | 唯一领域术语表 |
| [ADR 主题索引](docs/adr/README.md) | 按问题查阅合并后的决策、替代关系和原文 |
| [整体架构](docs/architecture/整体架构.md) | 产品分层、请求链路、数据与部署职责 |
| [产品范围](docs/architecture/产品范围.md) | 保留能力、应用边界与非目标 |
| [模块边界](docs/architecture/模块边界.md) | 模块依赖规则与 Sample 包归属，缓存模块另见[数据访问与缓存](docs/adr/README.md#数据访问与缓存) |
| [安全模型](docs/architecture/OAuth2-OIDC安全模型.md) | Bearer、登录会话、OIDC 与产品 BFF 的职责 |
| [现状与目标差异](docs/architecture/现状与目标差异.md) | 源码证据、未完成项与本次验证 |
| [summer4 迁移计划](docs/guides/summer4迁移计划.md) | 分阶段迁移、验收与回退 |
| [迁移与验收说明](docs/guides/迁移与验收说明.md) | Gradle 基线与后续完整质量门禁 |
| [Flyway 1.0.1 初始化与升级](docs/guides/flyway-1.0.1.md) | 新库初始化和已有 V240 数据库切换 |

需求和任务以 [GitHub Issues](https://github.com/abluepoint/summer/issues) 为准；最新 Summer UI 规格为 [Issue #69](https://github.com/abluepoint/summer/issues/69)。

### 管理端数据访问

实体读写优先使用 Summer Data JPA 的 `BaseRepository`，复杂读模型沿用 [SQL template](docs/adr/0006-use-sql-templates-for-complex-reads.md)。现有行锁、条件更新和批量关联 SQL 由 [JpaQueries](summer-manage-server/src/main/java/com/abluepoint/summer/sample/persistence/JpaQueries.java) 通过 JPA `EntityManager` 执行。参数按位置或名称绑定，涉及多次读写的业务操作由服务层划定事务范围。

Spring Security 的 OAuth 协议存储继续使用内置 JDBC 实现。迁移命令的独立运维连接和 Codex 桌面只读 SQLite 使用各自的连接，业务查询不复用这些连接。

### 平台文件存储库

在「文件管理 → 文件存储库 → 添加存储库」登记本地子目录或 S3 存储桶。本地根目录由 `summer.storage.root` 指定，默认是服务工作目录下的 `data/file-repositories`。多实例部署时应将该目录指向同一共享卷。

选择 S3 后默认使用已有存储桶。选择「创建新存储桶」时，填写未占用的桶名和具有 [创建](https://docs.aws.amazon.com/AmazonS3/latest/API/API_CreateBucket.html)及[访问验证](https://docs.aws.amazon.com/AmazonS3/latest/API/API_HeadBucket.html)权限的密钥（`s3:CreateBucket` 和 `s3:ListBucket`），点击「创建并添加」。若建桶成功但验证失败，请检查权限，改选「使用已有存储桶」重新登记。移除存储库只解除登记，桶和文件会保留。

新增 S3 库时在页面填写 Access Key ID 和 Secret Access Key。管理员可用「更换密钥」更新已有库。服务端使用部署主密钥（`SUMMER_SECURITY_MASTER_KEY` 或 `summer.sample.security.master-key`）加密保存每个库的凭据，保存前验证桶访问权限。已有未单独配置密钥的库继续使用 AWS SDK 默认凭据链。服务地址和区域仍由部署配置 `summer.storage.s3.endpoint` 和 `summer.storage.s3.region` 指定。列表统计需要列举桶内对象；读写及删除分别需要相应对象权限。刷新会遍历目录或分页列举存储桶，S3 的可用空间显示为「未提供」。

业务服务可注入 [`FileStorageService`](summer-manage-server/src/main/java/com/abluepoint/summer/sample/storage/FileStorageService.java)，用已授权的存储库 ID 取得文件操作对象。对象支持目录列表、创建目录、上传、覆盖写入、流式读取、按区间读取和删除。上传遇到同名条目会返回冲突，调用方负责关闭输入和返回的流。仓库登记与凭据维护由 `FileStoreManager` 提供。

在「文件管理 → 文件存储策略」分别配置个人用户头像、实名身份证、应用图标、系统 Logo 和邮件模板图片的存储库与目录。上传新图标前须配置应用图标策略。历史数据库图标仍可读取，替换或移除时会清除原图标内容。切换策略不搬迁已有文件。

[FileStoragePolicies](summer-manage-server/src/main/java/com/abluepoint/summer/sample/storage/FileStoragePolicies.java) 负责校验目录和策略版本、回滚时清理新文件、提交后清理旧文件。证件材料使用专用读写入口。需要向本机进程传递路径的临时附件使用 `FileStoreManager.Staging`，用完后关闭暂存目录。
