export default {
  'zh-CN': {
    'statistics.tenant': '活动租户',
    'statistics.chooseTenant': '请选择活动租户。',
    'statistics.unavailable': '无权读取',
    'statistics.noMetrics': '当前没有可读取的业务指标。',
    'statistics.snapshot': '库存快照时间',
    'statistics.scopeNote': '用户按企业成员主体去重；用户和审计按当前组织统计，字典按平台授权的数据范围统计。角色按当前租户统计，库存包括各状态。',
    'statistics.windowNote': '时间窗口仅用于执行开始时间及审计发生时间，包含起点、不含终点，最多 366 天。',
    'statistics.interfaceNote': '接口数为当前实时授权的 MVC 接口资源，按 HTTP 方法与路径去重；不含统计自身，调用仍需满足接口的其他约束。',
  },
  'en-US': {
    'statistics.tenant': 'Active tenant',
    'statistics.chooseTenant': 'Select an active tenant.',
    'statistics.unavailable': 'Access denied',
    'statistics.noMetrics': 'No business metrics are readable with the current permissions.',
    'statistics.snapshot': 'Inventory snapshot time',
    'statistics.scopeNote': 'Users are distinct enterprise member subjects. Users and audit events follow the current organization. Dictionaries are counted within the authorized platform data scope. Roles are enterprise-wide. Inventory includes all statuses.',
    'statistics.windowNote': 'The window applies only to execution start and audit occurrence times: inclusive start, exclusive end, at most 366 days.',
    'statistics.interfaceNote': 'Interfaces are currently authorized MVC resources, deduplicated by HTTP method and path, excluding statistics. Other endpoint constraints still apply to actual calls.',
  },
};
