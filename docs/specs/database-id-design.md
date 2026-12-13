# Summer 数据库 ID 生成方案

2026-12-13 · 实施说明 · 配套文档 [面向用户的业务编码](business-code-design.md)

**新接入的数据库 ID 与业务编码共用 [MySQL 预留号段、Redis 原子取号、MySQL 确认结果](sequence-allocation-design.md) 的机制。** 既有表保留原主键及引用关系。需要统一分配数字主键的新表可直接使用全局序号，需要 UUID 格式的表仍可使用 UUIDv7。

以一条计划任务执行记录为例，用户向同事报出 `ZX-20261213-000042`，系统用 `executionId` 关联执行尝试、进度和结果。一次执行重试三次，仍只有一个执行 ID 和一个执行编号，每次尝试有各自的 `attemptId`。

[BusinessNumbers](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/numbering/BusinessNumbers.java) 在应用层提供以下入口。调用方须在业务写事务外进入，回调运行在组件创建的事务中。先检查业务幂等结果，确认首次创建后再调用 `claim.get()`，同一回调多次调用返回同一对象。禁止把回调或候选号留到事务外使用。

| 入口 | 用途 |
| --- | --- |
| `numeric(id -> ...)` | 为新 BIGINT 主键表提供 Long，回调内显式插入 |
| `numeric(series, domain, claim -> ...)` | 同时分配数字主键和业务编号，`Assignment.id()` 按十进制字符串返回 |
| `create(series, domain, claim -> ...)` | 同时分配 UUIDv7 和业务编号，用于计划任务、执行和邮件记录 |
| `project(domain, projectId, claim -> ...)` | 保留项目原有确定性 ID 或客户端预选 ID，只登记业务编号 |

## 1. 同一套机制如何支持两种主键

全局 ID 使用独立序列 `(ID, GLOBAL, ENTITY, ALL)`，所有接入节点共享，跨企业、跨日期持续分配。假设数据库已预留 8001～9000，号段版本为 9。两个请求分别从 Redis 原子取得序号 8042 和 8043。

| 接入方式 | 序号 8042 对应的主键 | 持久化方式 |
| --- | --- | --- |
| 数字主键 | `8042` | 直接作为有符号 `BIGINT` 主键，Java 用 `Long`，新接口按十进制字符串传输 |
| UUIDv7 主键 | `01a26d38-ca7b-7acb-8791-578b1014dab5` | 服务端生成 UUIDv7，与序号 8042、版本 9 在同一业务事务中登记。业务表和所有外键仍使用 UUID |

上表演示两种映射选择。同一个 ID 序号只准确认一次，每张表固定一种主键类型。业务编号另取企业和业务类型对应的序列，例如 `ZX-20261213-000042`。两个序列独立增长，不能从展示编号推导主键。

**选型建议。** 新表若只需一个统一的数字 ID，直接保存序号，省去 UUID 映射。沿用 UUIDv7 的表在需要统一发号登记时才接入，Redis 负责分配登记序号，UUIDv7 的时间和随机位仍由本地生成。已有纯本地 UUIDv7 路径可以保留。单独生成 UUIDv7 本来就没有数据库计数锁，引入 Redis 会增加网络开销，收益在统一登记和追溯。

### 集群中的一次创建

1. 各应用节点共享权威 MySQL 写库和 Redis 序列键。[应用配置](../../summer-manage-server/src/main/resources/application.yml)已启用 Quartz JDBC 集群，实际主库和 Redis 切换策略在接入前核对。扩容和滚动发布均无需分配机器号。
2. 首次创建前准备候选。缓存命中只需一次 Redis 脚本，段耗尽时先由 MySQL 在短事务中推进预留上限和版本。Redis 不可用时由同一数据库序列限流单号分配。
3. 业务事务内认领幂等键，登记序号、版本和实际 ID，用插入语义保存实体及关联数据。已有 ID 冲突不能触发覆盖更新。提交后再返回结果或通知外部系统。旧请求重放和故障接管读取原 ID。
4. 主键唯一约束、全局序号占用记录和业务幂等键分别防止主键碰撞、跨节点重复占号和重复创建。版本表示号段的分配批次，与实体的乐观锁版本分别保存。

### UUIDv7 与既有持久化契约

- 沿用[共用持久化模块的 UuidV7](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/persistence/UuidV7.java)布局。最高 48 位记录 UTC 毫秒时间，版本与变体占 6 位，其余 74 位由安全随机源生成。不会把 Redis 序号截断后塞进 UUID。参见 [RFC 9562 §5.7](https://www.rfc-editor.org/rfc/rfc9562.html#section-5.7) 和 [§6.9](https://www.rfc-editor.org/rfc/rfc9562.html#section-6.9)。
- 新 UUID 表可使用 `BINARY(16)` 并按标准字节顺序存储，外键类型相同，Java 使用 `UUID`，对外用带连字符的小写字符串。已有 `VARCHAR(36)` 表保持格式，接入前确认消费者接受版本 7。
- 服务端持久化层封装分配器。采用应用分配数字主键的实体显式赋值后插入，避免再触发自增策略。保留 [BaseLongEntity](../../summer-data-jpa/src/main/java/com/abluepoint/summer/data/jpa/entity/BaseLongEntity.java) 的 `IDENTITY` 策略，遵循 [ADR 0003](../adr/0003-keep-summer-common-narrow.md) 和 [ADR 0006](../adr/0006-use-sql-templates-for-complex-reads.md)。

### 唯一性与顺序

- **唯一性有两层。** UUIDv7 提供概率唯一性，主键约束保证同一张表内没有两条已提交记录共用一个 ID。跨表通用引用携带资源类型和 ID。独立数据库各自的约束无法保证跨库绝对唯一，合库时仍须校验。
- **请求重试靠业务键。** 两个不同 UUID 也可能指向同一笔业务。保留[任务执行实体](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/task/TaskExecutionEntity.java)的 `(task_id, idempotency_key)` 和 `(task_id, fire_instance_id)` 唯一约束。[任务接管](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/task/TaskExecutionService.java)沿用已有执行记录。其他支持重试的创建接口应先检查业务幂等键及请求摘要。
- **ID 无法代表提交先后。** 数字序号在取号后可能遇到事务回滚、跨节点延迟或号段作废。节点时钟偏差、时钟回拨和同毫秒写入都可能改变 UUIDv7 的先后关系。列表按业务时间和 ID 组合排序，严格顺序使用专门的事件序号或版本。监控时钟偏差，随机源不可用时停止生成 UUIDv7。

### 冲突和故障

| 发生什么 | 处理方式 |
| --- | --- |
| 数字 ID 重发或占号记录冲突 | 回滚并查幂等结果。确认是缓存回退时，按原版本和令牌条件作废旧段，取新段限次重试。存量主键范围冲突则停发核对 |
| 明确为新生成的 UUIDv7 占号冲突 | 回滚整笔事务，确认幂等请求尚未成功，重新生成 ID 和相关引用，最多重试两次，持续冲突则告警并失败 |
| 幂等键已存在 | 重新鉴权，同键同内容返回原结果，同键不同内容返回冲突。名称或其他业务唯一键冲突按业务规则处理 |
| 数据库连接在提交时中断 | 先从恢复后的写库按幂等键查结果。结果未明时不创建另一笔记录 |
| 数据库不可用或切换可能丢失已提交数据 | 暂停确认写入。先核对旧主隔离、提交记录和外部回执，再恢复创建 |

## 2. 哪些表保留原策略

| 现有场景 | 处理与理由 |
| --- | --- |
| 账号、企业、客户等自增主键 | 多个应用节点写同一主库时仍可使用自增。维持既有外键和接口类型，客户路由继续使用 [username](../adr/0016-identify-customers-by-username.md) |
| [系统消息](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/identity/SystemMessages.java) | 继续使用数字 ID。批量已读、清空依赖 `id <= 确认边界`，随机位不具备该顺序语义 |
| [项目导入](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/development/ExecutionProjects.java) | 保留按企业、用户和来源项目生成的确定性 ID 及重试规则，保障同一来源重复导入仍关联原项目 |
| 已有 UUID、复合键、外部系统指定的标识 | 保留存量值、查询和路由。仅在验证兼容后，逐个接入新记录的生成入口 |

**接入边界。** 全局唯一覆盖共享同一 ID 序列和占号表的新分配范围。现有自增表、外部 ID、独立数据库仍按各自的约束识别。若迁移数字主键表，先停止旧发号方，核对历史最大已发 ID 和自增预留边界，再设置全局序列安全起点。

## 3. 实施验收

- 验证数字主键和 UUIDv7 两条路径，共用全局序列且序号不重复。模拟 Redis 过期、切主回退和数据库降级，核对业务结果、占号映射与版本。
- 至少两个独立进程固定在同一毫秒并发创建，覆盖重启和时钟回拨。核对成功请求数、落库行数、去重数和外键，验证 UUID 字节与字符串来回转换一致。
- 强制产生相同主键、相同业务键、相同请求键三类冲突，分别核对重试、业务拒绝和幂等返回。原记录内容始终不变。
- 模拟提交成功但响应丢失、节点中断后异机接管。核对执行记录、业务编号、尝试明细和通知次数。
- 回归历史 UUID 路由、项目重复导入和系统消息清空边界。数据库主键调整与业务编号上线可分别发布、分别回退。
