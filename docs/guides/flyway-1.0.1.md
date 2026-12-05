# Flyway 1.0.1 初始化与升级

## 新库

创建空的 MySQL 数据库，使用正常部署配置启动 Summer。Flyway 执行
[`V1_0_1__initialize_summer.sql`](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_1__initialize_summer.sql)。
脚本包含截至 V240 的应用表结构与项目初始数据。新库只有一条成功的 Flyway `1.0.1` 迁移记录。

## 已应用 V240 的数据库

1. 暂停应用及其他写入，完整备份目标库，在隔离 MySQL 实例验证恢复和升级。
2. 核对已有库已成功应用 V240，并与 1.0.1 初始化后的应用表结构一致。更早的库先使用对应版本升级到 V240。
3. 在维护窗口用 Flyway 的独立历史表参数建立 `1.0.1` 基线，验证该历史表只含一条成功的 `BASELINE`，且 1.0.1 不再执行其他迁移。将验证过的历史表原子换为 `flyway_schema_history`。
4. 用 Summer 1.0.1 启动，核对健康、业务数据和授权。确认后移除旧的历史表，回退使用维护前的完整备份。

后续迁移使用高于 `1.0.1` 的版本号。
