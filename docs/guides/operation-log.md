# 操作日志与服务节点定位

在 Spring MVC 处理方法或控制器上直接添加 `@Logable` 即可记录操作。默认无需修改业务表，也无需调用 `OperationLog.write`，日志的 `table_name` 和 `field_name` 保持 NULL。方法上的声明优先于类声明，因此单独的 `@Logable` 也可以取消类级关联。

## 按请求定位服务

从响应头取得 `X-Request-Id`，在有权访问运维数据的环境中用绑定参数查询。请求编号可能重复，请同时核对租户、操作和时间。

```sql
SELECT occurred_at, action, result, request_id, trace_id,
       service_name, server_ip, server_port
FROM summer_op_log
WHERE tenant_id = ? AND request_id = ?
ORDER BY occurred_at DESC;
```

服务定位只保存三个字段。HTTP 请求日志也输出这三个值，便于按 `requestId` 或 `traceId` 关联排查。

| 字段 | 取值 |
| --- | --- |
| `service_name` | Spring 的 `spring.application.name`，默认 `summer-manage-server` |
| `server_ip` | 优先使用部署注入的 `POD_IP`。未提供有效地址时，依次使用请求的本地地址、配置的绑定 IP 和本机地址 |
| `server_port` | 请求的本地监听端口。后台任务优先使用应用启动后实际绑定的端口，未取得时使用配置的正数端口 |

服务端不会从客户端 IP、Host 或转发头推断服务地址。缺失的历史数据保持为空。按服务、地址、端口和时间段查询可使用 `ix_op_log_endpoint_time` 索引。

## 在 Kubernetes 中定位 Pod

在 Deployment 的 `spec.template.spec.containers` 中找到 Summer 容器，将下列条目合并到现有的 `env` 列表。Kubernetes [Downward API](https://kubernetes.io/docs/concepts/workloads/pods/downward-api/) 将 Pod 主 IP 注入应用，即使代理通过环回地址连接，HTTP 请求和后台任务仍记录同一 Pod IP。端口取应用在 Pod 内的实际监听端口。

```yaml
env:
  - name: POD_IP
    valueFrom:
      fieldRef:
        fieldPath: status.podIP
```

在对应集群和命名空间中，将 `NAMESPACE` 设为命名空间，将 `SERVER_IP` 设为日志中的 `server_ip`。用[字段选择器](https://kubernetes.io/docs/concepts/overview/working-with-objects/field-selectors/)查看匹配的 Pod 和所在节点。

```sh
kubectl get pods -n "$NAMESPACE" --field-selector "status.podIP=$SERVER_IP" -o wide
```

核对应用名称、监听端口和 Pod 启动时间。使用宿主机网络时，多个 Pod 可能匹配同一个地址。[Pod 替换](https://kubernetes.io/docs/concepts/workloads/pods/pod-lifecycle/)后，IP 可能被复用。排查历史事件时，请按 `occurred_at`、`request_id` 和 `trace_id` 检索保留 Pod 元数据的集中日志。只有三个定位字段时，无法唯一还原已销毁的 Pod。

## 升级注意事项

Flyway `1.0.28` 会删除先前的五个额外节点字段及其索引。升级前保留数据库备份，停止所有仍依赖旧列的服务实例，再运行迁移并启动新版本。多副本部署时避免旧版实例在删列后继续读写。

## 可选的业务表关联

需要从业务记录反查操作日志时，同时声明表名和流水号字段名。在业务写入时调用 `OperationLog.write`，把回调收到的流水号作为绑定参数放进原有的 INSERT 或 UPDATE。只填写表名或字段名会触发配置错误。

```java
private static final String TABLE = "summer_system_message";
private static final String DELETE = "history_delete_log_id";

@DeleteMapping("/{id}")
@Logable(table = TABLE, field = DELETE)
@Field(param = "id", style = "messageIdStyle")
Map<String, Boolean> delete(@PathVariable long id) {
    log.write(TABLE, DELETE, serial -> messages.deleteHistory(id, false, serial));
    return Map.of("deleted", true);
}
```

每次带注解的请求生成一个 UUIDv7，存入 `summer_op_log.event_id`。日志的 `table_name` 和 `field_name` 保存注解声明。批量操作由同一条 SQL 的筛选条件决定更新范围，命中的所有行共用本次流水号。`send_log_id` 和 `history_delete_log_id` 只在 `summer_system_message` 表中，分别保存发送和删除的流水号。

```sql
SELECT m.id, l.event_id, l.action, l.principal, l.occurred_at
FROM summer_system_message m
JOIN summer_op_log l ON l.event_id = m.history_delete_log_id
WHERE m.id = ?;
```

业务写入和关联日志在同一事务中提交。校验失败或事务回滚时，系统在请求完成阶段尝试记录失败，业务行不写入失败流水号。未命中任何行的幂等操作保留请求日志。历史日志和未声明关联的审计记录允许两个关联字段为空。

在“接口资源”按路径筛选，核对 HTTP 方法和路径模板，点击“设置”修改“操作名称（Action）”。表名和字段名仅供查看。未配置时使用 HTTP 方法和路径模板，最多保留 80 个字符。修改后只影响后续请求，历史记录保留当时的名称。接口被新处理器替换后需要重新核对配置和权限。

## 按返回码定位失败

应用响应的 HTTP 请求日志新增 `returnCode`、`messageKey`、`recoveryAction`。例如同为 HTTP 409，31502 表示系统参数键重复，31503 表示版本过期。协议、无正文或旧数字结果缺少相关信息时允许为空。

操作日志沿用 `summer_op_log.detail_json`。有统一结果时记录数字返回码和恢复动作，有消息键时一并记录。历史记录可缺省这些字段。以下查询按租户和时间段汇总失败，适用于 MySQL。用执行环境的绑定参数传入范围。

```sql
SELECT JSON_UNQUOTE(JSON_EXTRACT(detail_json, '$.returnCode')) AS return_code,
       COUNT(*) AS failure_count
FROM summer_op_log
WHERE tenant_id = ? AND occurred_at >= ? AND occurred_at < ?
  AND result = 'FAILURE'
GROUP BY return_code
ORDER BY failure_count DESC;
```

操作日志仅覆盖声明记录的操作。需要所有 HTTP 请求的失败分布时，使用请求日志，按服务、状态和返回码统计。不要把请求编号、用户输入或错误正文作为指标标签。
