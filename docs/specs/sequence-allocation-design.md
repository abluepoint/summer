# Summer 数据库 ID 与业务编码共用的发号机制

2026-12-13 · 实施说明 · [方案一，数据库 ID](database-id-design.md) · [方案二，业务编码](business-code-design.md)

**MySQL 先提交号段上限和版本，Redis 在已提交的号段内原子取号，MySQL 随业务事务保存最终结果。** 两种用途共用分配逻辑，各用自己的序列。节点扩容不分配机器号。前提是同一序列只有一个权威写库，数据库切换须隔离旧主并保留已确认提交的事务。

## 代码与配置

数据库使用 [V1.0.21 序列与占号表](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_21__number_sequences.sql) 和 [V1.0.22 业务字段](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_22__business_codes.sql)。所有表保留原主键，存量数据不自动补号。MySQL 负责恢复和唯一性，应用通过 [NumberAllocator](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/numbering/NumberAllocator.java) 协调 [Redis 脚本](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/numbering/RedisNumberRanges.java) 与 [数据库事务](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/numbering/NumberStore.java)。

以下为 Spring 配置项，前缀为 `summer.numbering.`。

| 配置项 | 默认值 | 用途 |
| --- | --- | --- |
| `redis-enabled` | `true` | 关闭后从同一数据库序列逐号分配 |
| `namespace` | 继承 `spring.session.data.redis.namespace`，缺省 `summer` | 同库节点共用，同 Redis 的不同环境必须隔离 |
| `id-range-size` | 1000 | 全局 ID 每段大小，有效范围 1～1000000。业务步长为项目 10、任务 10、执行 100、邮件 10 |
| `fallback-per-second` | 200 | 每节点 Redis 异常时每秒允许的单号分配数。缓存访问失败后暂停尝试 3 秒 |
| `zone` | `Asia/Shanghai` | 根据数据库时间判断业务日期 |
| `execution-cycle`、`mail-cycle` | `DAY` | 选择 `ALL`、`YEAR`、`MONTH`、`DAY`，项目与计划任务固定为 `ALL` |

计数器 `summer.number.allocation` 通过 `outcome` 区分 Redis 命中、补段、逐号分配、限流、无效缓存和作废。数据库表中的 `serial_no` 对应下文的序号。任务创建幂等摘要存放在 `summer_task_definition.creation_key` 和 `creation_fingerprint`，实体乐观锁版本与号段版本保持独立。

## 1. 一条记录的两个号码

假设企业 A 创建一条任务执行记录。以下数值只用于展示一次发号过程。

| 用途 | 序列范围 | MySQL 已预留 | Redis 当前已取 | 本次候选 | 业务表最终保存 |
| --- | --- | --- | --- | --- | --- |
| 数据库 ID | 全局、永久 | 第 9 版，8001～9000 | 8041 | 8042 | 数字主键为 `8042`，UUID 表则保存新生成的 UUIDv7 |
| 执行编号 | 企业 A、执行、20261213 | 第 1 版，1～100 | 41 | 42 | `ZX-20261213-000042` |

数字主键直接使用 ID 序号。需要统一登记的 UUIDv7 实体也走同一分配流程，数据库把 ID 序号与实际 UUIDv7 绑定，UUID 仍由原有算法生成。业务流水只用于拼接展示编号。新建记录同时需要两项时，任意一项失败都不能对外返回成功。

**数据库分别保存号段版本和已提交的号码。** 序列表的版本代表最新获准使用的号段。执行编号发到 42 时，序列表仍可为第 1 版、上限 100。查询已发编号看发号记录，故障恢复看预留上限。Redis 无需定时把游标刷回数据库。

```mermaid
sequenceDiagram
    participant App as Summer 任一节点
    participant R as Redis
    participant DB as MySQL 写库
    App->>R: 按序列键请求候选
    alt 已有可用号段
        R-->>App: 原子递增并返回段内偏移
    else 当前节点取得补段资格
        R-->>App: 返回加载令牌
        App->>DB: 锁定序列行，推进上限和版本
        DB-->>App: 提交成功后返回新号段
        App->>R: 按令牌发布并重新取号
        R-->>App: 返回新段内偏移
    end
    App->>DB: 同一事务确认 ID、业务编号、业务记录与幂等结果
    DB-->>App: 提交成功后才能向用户展示
```

## 2. 数据结构

| 位置 | 关键字段 | 约束和职责 |
| --- | --- | --- |
| MySQL `summer_number_sequence` | `kind, domain_key, resource_type, period_key, reserved_to, version` | 前四列组成唯一序列键 K，全部非空。后两列为非负 BIGINT，初值 0，只能前进 |
| Redis 每个 K 一个 Hash | `state, token, version, base, size, used` | `base` 为号段起点减一，`used` 为已取数量。只保存当前号段，丢失后可废弃 |
| MySQL `summer_number_issue` | `K, serial_no, version, issued_value, resource_id, issued_at` | 唯一键 `(K, serial_no)` 防止重复使用同一序号，`(K, issued_value)` 保护最终值。只插入，删除业务记录后仍保留占用凭据 |
| 业务表及幂等记录 | 原主键、`business_code`、请求键、请求摘要及结果引用 | 主键、展示编号唯一索引和业务幂等键分别生效。幂等键包含实际业务范围，重放前重新鉴权 |

全局 ID 的 K 固定为 `(ID, GLOBAL, ENTITY, ALL)`，跨企业和日期共用。展示编号例如 `(CODE, ENTERPRISE:ent-a, EXECUTION, 20261213)`。平台使用 `PLATFORM:platform`，长期序列使用 `ALL`。授权域取自服务端。Redis 键包含环境和无歧义编码的 K，按序列分散到不同槽位。数据库可用内部序列行 ID 缩短发号记录的索引，仍须保留 K 的唯一约束。

发号记录与业务行在同一数据库事务内提交。登记原始序号能在 Redis 回退、业务行删除后继续拒绝重号。若一个已有表永久保留占号记录、具有相同范围的唯一约束并能恢复映射，可由该表承担登记职责，避免重复写入。

## 3. 三个操作

### A. 从 Redis 取一个候选号

应用调用 `allocate(K)`。使用 Summer 已有的 [StringRedisTemplate 与 RedisScript 调用方式](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/runtimeconnection/RuntimeFileRequests.java)，单键短脚本完成检查和增量操作。

1. 只有 `READY` 且字段完整、`0 ≤ used < size` 时，才执行 `HINCRBY key used 1`，返回令牌、版本、基数和新偏移。应用以带溢出检查的整数加法计算 `serial = base + offset`。
2. 段已用尽或键缺失时，第一个请求用同一脚本将状态改为 `LOADING`，写入全新随机令牌和有界超时，负责补段。其他请求短暂退避后重读。无效状态不发号。
3. 基数和版本按十进制字符串传递，Lua 只对有界的小偏移做数值运算。脚本只访问一个键。需要两种编号时可并发发起两次调用，业务原子性由最后的数据库事务保证。

依据 Redis 官方文档的 [Lua 脚本原子执行](https://redis.io/docs/latest/develop/programmability/eval-intro/)和 [HINCRBY](https://redis.io/docs/latest/commands/hincrby/)。原子性覆盖单次脚本执行，无法单独保证切主后游标不回退。

### B. 在 MySQL 预留号段

补段在业务写事务开始前完成，使用独立短事务。先按 K 做幂等建行，已有行保留原值，再按唯一键 [SELECT … FOR UPDATE](https://dev.mysql.com/doc/refman/9.7/en/innodb-locking-reads.html) 读取 `reserved_to = H`、`version = V`。确认步长 S 为正且不会溢出，更新为 `H + S`、`V + 1` 并提交。只允许成功提交的请求发布区间 `[H + 1, H + S]`。并发补段即使发生，也只能拿到互不重叠的区间。

发布脚本仅在状态仍为 `LOADING` 且令牌匹配时，将状态改为 `READY`，保留该令牌，写入 `version=V+1, base=H, size=S, used=0`，清除加载超时并按周期设置缓存有效期。令牌失效、提交结果未知、发布超时均不得重置原段游标。废弃不确定的分配结果，再次读取 Redis 或另取新段。节点在数据库提交后崩溃，最多损失尚未使用的号码。

### C. 在 MySQL 确认最终结果

1. 先鉴权并校验请求。已有幂等结果可直接复用。首次请求在进入业务写事务前备好候选，耗时校验、Redis 调用与补段都放在业务锁之外。若进入事务后才发现缺号，退出事务再准备，避免占着连接等待第二条连接。
2. 在业务事务内再次校验权限、对象状态和幂等键。先认领请求，再按 ID、业务编码的固定顺序插入占号记录，写业务行和结果引用。同键同内容复用原结果，同键不同内容返回冲突。竞争失败的候选丢弃。
3. 提交后才返回 ID、展示编号或发送通知。回滚时业务行和占号记录一起撤销，Redis 游标不回退，号段上限不回退。提交结果未知时先查权威写库的幂等记录，无法确定结果时不重复创建。

号段版本用来标明来源。第 2 段启用时，第 1 段已经取出、仍在处理的号码可以正常提交。确认时依赖占号唯一键，无需逐笔锁定序列表或要求候选版本等于最新版本。

## 4. 故障如何恢复

| 情形 | 处理方式 |
| --- | --- |
| Redis 键丢失或过期 | 例如已用到 42，MySQL 已保留到 100。废弃该段剩余号码，从 101 开始预留新段 |
| Redis 切主、旧快照或双主返回同一候选 | 已知切换时先废弃受影响缓存。漏检时由占号唯一键拦截，整笔事务回滚，先查业务幂等结果。确认是旧号重发后，按旧版本和令牌条件作废缓存，申请新段并限次重试，持续冲突报警停发 |
| Redis 超时或暂时不可用 | 丢弃结果不明的候选。限流后使用相同 MySQL 预留流程，步长为 1，直接使用已提交的新号码。恢复后换新段，禁止把数据库预留上限写成旧段的已用游标 |
| MySQL 不可写 | 即使 Redis 有余号也无法确认业务，停止返回成功。恢复后查幂等结果再继续 |
| 数据库回档或切主丢失已提交事务 | 暂停发号，隔离旧主，核对占号记录、备份、日志和外部回执，恢复可信上限与版本，切换缓存命名空间。无法证明安全起点时保持停发 |
| 业务编号规则或其他唯一字段冲突 | 按对应约束处理，禁止将所有唯一键冲突都当作 Redis 回退重试 |

Redis 默认异步复制，切换可能丢失已确认增量，[Redis 复制说明](https://redis.io/docs/latest/operate/oss_and_stack/management/replication/)也说明了 `WAIT` 的边界。该机制保证同一权威数据库内最终提交结果不重号，允许候选被丢弃、出现跳号及提交顺序交错。若要求严格无缺号，应单独采用业务提交时逐笔串行发号。

## 5. 性能与验收

自动化用例见 [BusinessNumbersTest](../../summer-manage-server/src/test/java/com/abluepoint/summer/sample/numbering/BusinessNumbersTest.java) 与 [RedisNumberRangesTest](../../summer-manage-server/src/test/java/com/abluepoint/summer/sample/numbering/RedisNumberRangesTest.java)。后者只在环境提供 `SUMMER_NUMBER_REDIS_PASSWORD` 时执行，连接本机 6379，可用 `SUMMER_NUMBER_REDIS_DB` 指定逻辑库。测试只使用随机前缀的独立键。

初始压测可设 ID 每段 1000 个，热门业务流水每段 100 个，低频业务缩小步长。连续创建 1000 条同企业同日同类型记录且完整消耗号段时，ID 预留 1 次，业务编号预留 10 次，共 11 次计数行推进。每次创建仍要提交业务数据和占号记录。减少的是热点行更新，实际耗时取决于网络、索引和负载。

- 以相同业务输入对照逐笔更新计数行、Redis 号段和 Redis 故障降级，记录吞吐、分配及整笔创建的 P95/P99、锁等待、池占用、补段次数、废号数量与冲突类型。UUIDv7 增加本地生成基线。
- 至少两个应用进程并发抢同一序列首号和末号。注入补段提交后崩溃、延迟发布、旧快照重放、业务回滚、硬删除后重放、响应丢失和跨日重试。核对每个已提交结果只有一个归属，预留上限覆盖所有已发序号，数据库版本不回退。
- 通过新增 [Flyway 迁移](../../summer-manage-server/src/main/resources/db/migration/mysql)建表。存量同格式编号先核对并初始化安全上限，停止旧分配路径后再启用新路径。回退只切换到使用同一上限的数据库分配，保留占号记录。
