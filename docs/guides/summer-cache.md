# Summer Cache 接入和验收

## 选择边界

引入 `summer-cache-starter` 或已有的 `summer-boot-starter`，版本由 `summer-dependencies` 管理。配置 `summer.cache.enabled=true` 后装配缓存。单进程可使用 `local`，多进程共享使用 `two-level`。框架依赖已有的 Spring Data Redis 连接及主数据库事务管理器。管理服务的[运行配置](../../summer-manage-server/src/main/resources/application.yml)保留原有节点和 TTL 环境变量兼容入口。

| 区域 | 可信输入和缓存对象 | 读取前仍需完成 |
|---|---|---|
| public-branding | 仅全局公开的名称、备案、Logo URL | 不缓存文件内容和存储位置 |
| system-parameter | 平台参数键、记录 ID、版本、状态、范围指纹及只读值 | 接口权限、范围内的轻量元数据查询 |
| dictionary-snapshot | 平台字典身份、发布版和生效修订号对应的不可变快照 | 选中版本、发布和启用状态、项可见性 |
| dictionary | 主体、可见项集合、版本和范围限定的公开结果 | 当前接口及数据范围校验 |
| authorization | 当前域、平台目录版本和有效角色集合对应的用户权限集合 | 活动身份、成员关系、授权版本、资源绑定及委托资格，权限投影仅留在 JVM |
| data-applications | 当前授权版本、范围、主体和业务投影摘要 | 范围内查询和返回前的结果比对 |

登录会话、验证码、统一发号和任务租约保留原有协议。需要逐次核实的业务状态不适合直接作为公共缓存的返回值。

## 最小配置

```yaml
summer:
  cache:
    enabled: true
    mode: two-level
    namespace: example-prod
    node-id: ${INSTANCE_ID}
    poll-interval: 250ms
    sync-interval: 5s
    regions:
      catalog:
        scope: tenant
        consistency: bounded
        local-ttl: 5m
        redis-ttl: 30m
        max-staleness: 30s
        maximum-size: 10000
        max-value-bytes: 1048576
        distributed-lock: true
        jitter-percent: 10
        cache-null: false
        null-ttl: 30s
```

接入方在业务主库安装[版本表](../../summer-manage-server/src/main/resources/db/migration/mysql/V1_0_23__cache_versions.sql)。管理服务使用 Flyway 1.0.23。其他应用可使用自己的迁移版本，或提供 `CacheVersions` 实现。所有写入者必须在业务事务内推进对应标签。绕过应用直接写表的操作也要同步推进版本。不同应用和环境使用不同命名空间，同一集群的节点使用相同命名空间、相同主库、不同且稳定的节点 ID。管理服务可设置 `SUMMER_CACHE_NAMESPACE` 和 `SUMMER_SAMPLE_CACHE_NODE_ID`。节点重建前确保旧实例释放同一 ID。

- `EVENTUAL` 使用通知、后台校对与缓存到期。可用于容忍短时旧值的内容。
- `BOUNDED` 要求最近一次可信确认在 `max-staleness` 内，L2 回填保留原确认时间。保持节点时钟同步。后台校验间隔宜小于可信期限。超期的旧值不能通过一次 Redis 读续期。
- `STRICT` 必须在调用前准备当前权威证明，包含会影响结果的全部版本与可见性条件。框架验证必填和边界，证明的真实性由接入端负责。禁止使用请求自报的身份或历史登录声明作为证明。

## 读取与修改

```java
var scope = CacheScope.tenant(verifiedEnterpriseId);
return cache.get(scope, "catalog", code, CatalogEntry.class, () -> repository.load(code));
```

`CacheScope` 支持 GLOBAL、PLATFORM、TENANT、ORGANIZATION、USER、AUTHORIZATION。区域与实际身份的隔离级别必须一致。版本标签按区域、授权域、组织、主体及业务键区分，正文标识另含类型、格式代号和证明。请返回深度不可变的具体类型，使用 Record 封装集合并复制其中的可变成员。不要缓存 Entity、流、会话或凭据。空值缓存只能表示已经确认的不存在，异常和拒绝不写入空值。

在修改方法的写事务里调用 `cache.evict(scope, "catalog", code)`。同一作用域整区失效使用 `cache.evictAll(scope, "catalog")`。同一业务键下多个证明共享失效标签。跨用户结果应同时依靠授权修订号变更或相应用户的失效操作。写事务中的读取直接走加载器，防止读到旧值或提前公开尚未提交的结果。

注解可用于经 Spring 代理调用的独立服务。为以上租户区域提供 `CacheScopeResolver` Bean，从已验证的请求上下文返回作用域。内置解析器只提供全局作用域。键可以是固定文字或 `#code` 形式的单个字符串、数值或 UUID 参数，编译启用 `-parameters`。不执行任意表达式。

```java
@SummerCacheable(name = "catalog", key = "#code")
public CatalogEntry load(String code) { return repository.load(code); }

@Transactional
@SummerCacheEvict(name = "catalog", key = "#code")
public void save(String code, CatalogEntry entry) { repository.save(code, entry); }
```

保持认证、数据范围判断及审计在缓存方法外。写入使用同一事务管理器和 REQUIRED 传播，不在内部新开独立提交。跨 JVM 热点锁只用于合并加载，正确性仍由版本比较保证。等待超时回源且不回填。Redis 不可用时未命中请求直接加载，权限依据不可用时拒绝受保护请求。

## 发布与观察

先升级主库，确认迁移完成，再启动对应节点。涉及旧写入节点时，切换期间暂停该区域的缓存读取并保持所有新写入者使用新协议，或在维护窗口统一切换。无法确认旧写入期间的版本时，在所有节点使用新命名空间冷启动。回滚时保留新增表，旧版节点仍按原协议工作。恢复数据库快照后也应更换命名空间。禁止清空共享 Redis。命名空间通过哈希标签保证脚本使用同一 Redis 槽位，单个命名空间的吞吐受该槽位限制。

Micrometer 使用静态区域名 `area` 和层级 `tier`。观察 `summer.cache.region.requests`、`hits`、`hit.ratio`、`loads`、`entries`、`rejected`、`failures` 和 `duration` 的相应区域指标。耗时按本地命中、Redis 查找和加载器记录 P50/P95/P99。后台观察 `summer.cache.pending`、`summer.cache.last.sync`、`summer.cache.sync.failures`、`summer.cache.invalidation.delay`。管理服务原有运行诊断继续提供进程累计计数。禁止把主体、租户、键和值作为指标标签。

## 验收

```sh
./gradlew verifyModuleBoundaries :summer-cache:test :summer-cache-autoconfigure:test :summer-manage-server:bootJar
./gradlew :summer-manage-server:cacheClusterCheck
```

第二条命令要求通过受控环境注入 `CACHE_TEST_MYSQL` 和 `CACHE_TEST_REDIS`。仅用于本机 MySQL 3306 和 Redis 6379。测试使用随机创建的临时 MySQL schema、Redis 独占前缀和两个真实 HTTP JVM，结束后删除本轮资源并验证不存在。测试通过实际登录和测试签发的 Bearer 令牌检查读取与撤权。撤权夹具在另一 JVM 的事务里删除测试用户角色并递增授权版本。故障演练只删除测试前缀内的键，不重启共享服务。

一级命中验收使用真实连接工厂和数据源计数，先确认冷读使两个计数器增加，再对同键执行 100000 次读取。所有读取必须命中，Redis 和 JDBC 连接获取均须为 0。完整 HTTP 的 Hibernate 语句数量单独记录，包含身份、授权、数据范围和审计等开销，不能按缓存命中推算整条请求的 SQL 数。

[2026-12-13 双 JVM 验收记录](../acceptance/summer-cache-cluster-20261213.json)中列出分项计数、首轮失败、复跑范围、缓存模块制品摘要和本机开发环境检查结果。
