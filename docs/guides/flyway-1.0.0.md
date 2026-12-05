# Flyway 1.0.0 初始化与升级

## 新建 MySQL 数据库

创建空数据库并用正常的部署配置启动 Summer。Flyway 会执行
[`V1_0_0__initialize_summer.sql`](https://github.com/abluepoint/summer/blob/v1.0.0/summer-sample/src/main/resources/db/migration/mysql/V1_0_0__initialize_summer.sql)，
一次建立截至 V238 的表结构和初始数据。新库的 `flyway_schema_history` 只有一条
`1.0.0` 成功记录。后续迁移使用更高的版本号，例如 `V1_0_1__description.sql`。

## 从 1.0.0 之前的数据库升级

1. 暂停应用和其他数据库写入，备份整个数据库（含 Flyway 历史），并在隔离环境验证备份能恢复。
2. 用 [整理前的版本](https://github.com/abluepoint/summer/tree/54c5a25eedd912ca52c43a43421b48a4fcafb4a1)
   的 Flyway 迁移执行升级和校验。确认全部预期迁移都已成功应用，最后一版为
   `238`（`V238__system_settings.sql`）。需要历史授权桥接的环境先用对应版本完成受控迁移。
3. 确认连接的是目标库，并且归档表名尚未使用。暂时保留原历史表以便回退。

   ```sql
   RENAME TABLE flyway_schema_history TO flyway_schema_history_pre_1_0_0;
   ```

4. 用具备目标库 DDL 权限的 Flyway 连接配置，以 `1.0.0` 建立基线。
   URL、账号和密码通过受控配置注入，执行前核对目标库。

   ```sh
   flyway -baselineVersion=1.0.0 baseline
   ```

5. 确认历史表中只有一条 `version = '1.0.0'`、`type = 'BASELINE'`、
   `success = 1` 的记录，再启动 Summer 1.0.0。Flyway 会把初始化脚本视为
   已达到的基线。应用就绪后核对业务数据和授权，然后恢复流量。

如果基线或启动校验失败，在暂停写入的状态下保留失败现场。保全新历史表后，把
`flyway_schema_history_pre_1_0_0` 改回 `flyway_schema_history`，
用原版本启动。若升级期间业务结构或数据已变化，使用已验证的完整备份恢复。
