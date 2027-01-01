# ADR 0075 定时任务由平台统一管理

2026-12-31，已接受。沿用 [0065](0065-manage-menu-clients-and-groups.md) 的菜单分组和 [0069](0069-version-plugin-extension-points-and-configuration-reads.md) 的插件扩展机制。

平台管理员从「设置 → 平台与系统 → 定时任务」进入。菜单标识 `tasks`、页面地址 `/tasks` 保持稳定。切换租户不改变任务列表、执行记录、授权或调度。企业统计不再提供任务指标。

平台角色分别控制入口和 `/api/v1/platform/tasks` 下的接口。任务列表、类型、执行历史与进度流使用 `platform.tasks.read`，创建、编辑、暂停、恢复与立即执行使用 `platform.tasks.write`。进度流在发送后续事件时复核平台授权。旧租户授权不能访问平台任务。

只有平台域 Spring 插件可声明 `summer.task.handler@1`。任务名、任务编号、执行编号和幂等记录由平台统一管理。执行上下文包含任务标识、类型、幂等键、参数及进度回调，详见[插件示例](../guides/examples/task-example/README.md)。

升级前停止旧版调度节点。迁移 1.0.45 将原有租户任务、回执和执行数据一起归档到 `summer_legacy_task_*`，空库不保留归档表。平台调度从空列表启动，移除旧任务的 Quartz 注册，保留系统恢复作业。历史任务不会自动以平台身份运行。平台管理员按需重新创建计划和分配权限。
