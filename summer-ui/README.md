# Summer UI

Summer UI 是独立的 React/Vite 前端，基于官方 `arco-design/arco-design-pro`
`v2.8.1` 生成。官方模板在基线生成时固定到提交
`bb6aebcceca6b294b438be4c13dc7328ee80d70b`，详见
[`BASELINE.md`](./BASELINE.md)。本目录不复制或依赖仓库外的旧 UI 项目。

## 开发

使用仓库提交的 `yarn.lock` 和 Yarn 1 安装依赖：

```bash
yarn install --frozen-lockfile
yarn dev
```

本子项目安装依赖时不会自动安装 Git hooks；需要本地检查时运行下方检查命令。
官方模板的 `prepare` 会在安装时执行 `husky install` 和 `husky add`，
但本目录位于仓库子目录，在 Git worktree 中执行会因找不到 `.git` 而失败，
也可能改动仓库根的 hooks。因此 Summer UI 移除了该自动步骤。

检查和生产构建：

```bash
yarn typecheck
yarn lint
yarn lint:style
yarn test
yarn build
yarn test:proxy
yarn test:proxy:production
```

Summer UI 由 Node/Vite 独立构建。Gradle 不调用前端包管理器，也不把
`summer-ui/dist` 嵌入 Summer Sample JAR。浏览器只访问 Summer UI 的单一
origin；开发时 Vite 在 `5173` 提供页面并把认证、协议和业务请求代理到
内部 Spring 服务（默认监听 `8080`），因此 `8080` 不是用户登录入口。

## 导航基线

- 顶部业务菜单默认显示已获授权的「智能体」。桌面端的业务菜单起点跟随左侧设置菜单或智能体会话栏的右边界，空间不足时优先留出右侧操作区。手机顶栏保持单行，只有一个业务页面时可直接进入。有多个页面时，点当前业务名或「业务」展开抽屉，按目录浏览。超过 6 个页面时可按目录名或页面名搜索。
- 右上角的齿轮图标打开设置，首次优先打开「系统管理 → 页面设置」，后续记住同一账号、租户和客户端上次打开的设置页。
- `Customer` 示例保留 `/customer/drawer`、
  `/customer/modal` 和 `/customer/page` 三种交互模式；它们共用公开的
  `/customer/detail/:username` 详情深链接，Sample 示例用户名为 `summer.demo`。
- `/oauth2/callback` 完成 OIDC PKCE 回调，不在示例导航中展示。
- 官方示例路由仍使用其原始 URL，菜单统一放在 `Arco Pro 示例` 下，便于
  对照上游页面和开发 Mock。
- 默认语言为简体中文，导航栏保留 `zh-CN` 和 `en-US` 切换。

浏览器真实登录、同源代理、令牌存储、验收和回滚说明见
[`AUTH.md`](./AUTH.md)。部署路由、外部 issuer 和完整验收见
[`docs/guides/summer4-deployment-93.md`](../docs/guides/summer4-deployment-93.md)。
官方示例可以使用上游开发 Mock；Summer 业务和安全路由没有 Mock 回退。

「设置 → 访问控制 → 菜单管理」按客户端筛选。选择「业务菜单」可编辑顶栏的智能体名称、图标、排序和启停状态，图标可恢复为默认星芒或改成「无图标」。选择「设置菜单」可维护左侧菜单和分组。

「设置 → 平台与系统 → 插件管理」有两个独立功能菜单。「数据源管理」维护插件使用的运行数据源、表前缀或独立 Schema 及初始化方式。「插件列表」上传 OSGi 主 JAR 并回显包内信息，管理员确认安装后可启停、诊断、卸载和查询操作记录。同一 ID 的其他包不能覆盖已安装插件。插件业务页由插件包提供，菜单和接口另行授权。详见[插件接入指南](../docs/guides/summer-plugin.md)。

[Agent 执行](../docs/acceptance/agent-execution-codex-messages.md)展示当前 Codex 会话中可见的 Dot 任务、消息、回信、提问与反馈。展开「最近步骤」按事件顺序查看进度和工具操作。摘要可能省略中途消息，页面在轮次进入视口后补读，已完成轮次在本次打开期间复用结果。不会读取关联会话、公开工具返回内容或展示模型内部推理。

点击「新增分组」，填写名称、所属客户端和排序。编辑该客户端的根菜单，选择「所属分组」后保存。分组有可见菜单时才出现在导航中。删除分组前先移出其中的菜单。管理员可以维护当前账号导航中不可见的配置，导航仍按授权和上级启停状态过滤。

标准 Web 界面同时读取平台字典 `menu-client` 中的 `web`（设置菜单）和 `web-business`（业务菜单）。通过 `VITE_MENU_CLIENT_CODE` 指定其他客户端时只读取对应编码。详见 [菜单客户端与分组](../docs/adr/0065-manage-menu-clients-and-groups.md)。
