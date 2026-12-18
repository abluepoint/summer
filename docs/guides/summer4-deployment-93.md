# Summer 4 单 origin 部署与 #93 验收

## 构建和配置

后端默认通过 Cargo 编译当前平台的原生文件辅助程序，需要 Rust 工具链。跨平台产物需按下方容器镜像步骤指定辅助程序目录。

后端从仓库根目录执行 `./gradlew :summer-manage-server:bootJar`；前端在 `summer-ui/`
执行 `yarn install --frozen-lockfile`、`yarn build`。两套构建互不调用。
Sample JAR 不包含 `summer-ui/dist`。前端使用官方 Arco Pro v2.8.1 模板，固定提交
`bb6aebcceca6b294b438be4c13dc7328ee80d70b`、Yarn 1 和唯一的 `yarn.lock`；
上游路由清单和版本来源见 `summer-ui/BASELINE.md`。

| 场景 | 浏览器 origin / issuer | 后端地址 | redirect URI | post-logout URI |
| --- | --- | --- | --- | --- |
| 本地开发默认 | `http://127.0.0.1:5173` | 内部 `http://127.0.0.1:8080` | `http://127.0.0.1:5173/oauth2/callback` | `http://127.0.0.1:5173/login?logout` |
| 隔离验收示例 | `http://127.0.0.1:5193` | 内部 `http://127.0.0.1:8093` | `http://127.0.0.1:5193/oauth2/callback` | `http://127.0.0.1:5193/login?logout` |
| 生产 | `https://<public-host>` | 内部 Spring 地址 | `https://<public-host>/oauth2/callback` | `https://<public-host>/login?logout` |

本地开发默认无需设置 issuer；Sample 的默认配置已经把认证公开地址设为
Summer UI 的 `5173`，而 Spring 的 `8080` 只作为 Vite 的内部代理目标。启动
Sample 和 `summer-ui` 后，浏览器只打开 `http://127.0.0.1:5173`，不直接访问
8080。若使用隔离端口，本地联调需要对同一个 Sample 进程设置
`SUMMER_SAMPLE_ISSUER`、`SUMMER_SAMPLE_REDIRECT_URI`、
`SUMMER_SAMPLE_POST_LOGOUT_REDIRECT_URI` 为表中的外部地址，并用
`SUMMER_BACKEND_ORIGIN=http://127.0.0.1:8093 VITE_ENABLE_MOCK=false yarn dev --host 127.0.0.1 --port 5193 --strictPort`
启动 Vite。生产设置相同三项为公开 HTTPS origin，并把
`SUMMER_SAMPLE_SESSION_COOKIE_SECURE=true`、`SERVER_FORWARD_HEADERS_STRATEGY=framework`。
后者让 Spring 按 Caddy 提供的 `X-Forwarded-Proto`/`X-Forwarded-Host` 生成登录
重定向；仅在后端只接受可信反向代理流量时启用。只设置 HTTPS issuer 而不处理
转发头会使登录重定向落到 HTTP，真实浏览器验收已复现该失败。数据库由
`SPRING_DATASOURCE_URL`、
`SPRING_DATASOURCE_USERNAME` 和安全注入的 `SPRING_DATASOURCE_PASSWORD` 提供。
账号密码、Token 和密钥不要写入 Vite 变量或部署文件。

Summer Sample 的持久化运行配置必须同时提供 `SPRING_DATASOURCE_URL`、
`SPRING_DATASOURCE_USERNAME` 和 `SPRING_DATASOURCE_PASSWORD`；本地配置示例可使用
`jdbc:mysql://127.0.0.1:3306/summer`，运行账号使用受限的 `summer_app`，密码只从
受控运行时 Secret 注入。`SPRING_FLYWAY_LOCATIONS` 可覆盖迁移位置，默认值为
`classpath:db/migration/mysql`；`SPRING_FLYWAY_ENABLED` 仅用于受控测试或运维场景。
运行 profile 不使用 Hibernate `create`/`create-drop`，结构由 Flyway 管理，Customer
基线迁移会保留已有 `summer_customer` 行。root 账号只用于数据库初始化和授权，不能
进入应用进程配置。

生产示例为 `summer-ui/deploy/Caddyfile`。设置 `SUMMER_PUBLIC_HOST` 为公开域名，
`SUMMER_UI_DIST` 为前端构建产物的绝对路径，`SUMMER_BACKEND_ORIGIN` 为后端内部
HTTP origin，然后运行 `caddy run --config summer-ui/deploy/Caddyfile`。Caddy
使用公开域名自动提供 HTTPS；证书和 DNS 按部署环境准备。反向代理仅把
`POST /login`、`/api/**`、`/apps/**`、`/oauth2/**`（排除 SPA callback）、
`/.well-known/**`、`/connect/**` 和 `/csrf` 发往 Spring。`GET /login`、
`/oauth2/callback`、`/customer/**`、官方页面深链接及未知前端路径由静态文件和
`index.html` fallback 处理。前端的 OIDC authority 默认取浏览器 origin；
只有部署在等价公开地址时才设置 `VITE_OIDC_AUTHORITY` 等覆盖变量。

## 容器镜像

从仓库根目录执行以下命令。将仓库地址和版本替换为实际值，并先登录有推送权限的镜像仓库。每个标签都包含 `linux/amd64`（x86-64）和 `linux/arm64` 两种镜像，节点按自身架构拉取。

```sh
REGISTRY=registry.example.com/team
TAG=1.1.0

sh summer-client/build-helpers.sh
./gradlew -PsummerRuntimeHelpersDir="$PWD/build/summer-runtime-helpers" :summer-manage-server:jib --image="$REGISTRY/summer-manage-server:$TAG"
docker buildx build --platform linux/amd64,linux/arm64 \
  --tag "$REGISTRY/summer-ui:$TAG" --push ./summer-ui
```

脚本使用 Docker Buildx 编译两个架构的 Rust 文件辅助程序，也可以直接使用构建系统预先交付的同结构目录。随后 Jib 构建和推送 Java 21 镜像，服务端按当前架构选择程序。多架构后端产物通过镜像仓库交付。前端 Dockerfile 在构建平台上运行 Vite，最终镜像用目标架构的 NGINX 提供 `dist`。用 `docker buildx imagetools inspect "$REGISTRY/summer-manage-server:$TAG"` 和相同命令检查 `summer-ui` 标签下的两种架构。

后端监听 `8080`，沿用本节前述数据库、Redis 和公开 OIDC 地址配置。使用本地文件库时，用 `SUMMER_STORAGE_ROOT` 指向挂载的持久化目录。NGINX 监听 `80`。`SUMMER_BACKEND_UPSTREAM` 接受集群内的 `主机名:端口`，默认 `summer-manage-server:8080`。由 Traefik 终止公网 TLS 时，给 NGINX 设置 `SUMMER_PUBLIC_SCHEME=https`，让 Spring 使用公开 HTTPS 地址生成回跳。本地 HTTP 联调使用默认值 `http`。

NGINX 延续同源分流，`GET /login` 和 `/oauth2/callback` 由前端处理，`POST /login`、API、协议流量和 WebSocket 发往 Spring。可在 `summer-ui` 目录指定已构建镜像运行同一套代理验证。

```sh
SUMMER_PROXY_TEST_NGINX_IMAGE="$REGISTRY/summer-ui:$TAG" yarn test:proxy:production
```

## 登录转发应用

拥有平台应用管理权限的用户可在「应用管理 → 应用列表」选择「新增应用」，将应用类型设为「登录转发」，
直接填写应用服务路径及后端 HTTP 或 HTTPS 地址。上游页面在 Summer 的公开 origin
下运行，运营人员应接入与 Summer 处于同一信任边界的服务。例如应用服务路径为
`/apps/inventory`，转发目标为 `http://inventory.internal:8080/web`，访问
`/apps/inventory/orders?status=open` 会转发至上游的 `/web/orders?status=open`。
Summer 登录完成后返回原访问地址，每次转发检查当前企业和成员状态。上游页面用相对 URL
或以应用服务路径为前缀的 URL 加载资源和调用接口。代理提供 `X-Forwarded-Prefix`，
过滤 Cookie、Authorization 和上游 Set-Cookie，支持普通 HTTP 请求及应用内重定向。

## 可重复路由验证

`yarn test:proxy` 启动独立的 Vite 和假后端，关闭 Mock，对 22 条 HTTP 请求和
WebSocket 升级逐项验证分流。`yarn test:proxy:production` 在 `yarn build` 后通过
Caddy 容器加载生产配置并执行同组验证，需要可用的 Docker daemon 和 `caddy:2` 镜像。
应用登录、成员校验与上游响应还需通过 Spring 和实际服务验证。

公开 HTTPS origin 的本地复验使用同一 `Caddyfile`，令容器站点为
`SUMMER_PUBLIC_HOST=localhost:8194`、宿主映射 `127.0.0.1:5194:8194`，后端内部
地址仅给 Caddy 的 `SUMMER_BACKEND_ORIGIN`。后端的 issuer、redirect、logout 分别
设为 `https://localhost:5194`、`https://localhost:5194/oauth2/callback`、
`https://localhost:5194/login?logout`，并启用上述转发头和 Secure Cookie 设置。
在真实 PostgreSQL 后端、Mock 关闭、Caddy 内部测试证书下执行
`SUMMER_E2E_HTTPS_ORIGIN=https://localhost:5194 SUMMER_E2E_PASSWORD_FILE=<私有口令文件> yarn test:e2e:public-issuer`
及将 `SUMMER_E2E_ORIGIN` 设为相同 origin 的 `yarn test:e2e:narrow`。脚本的浏览器
上下文仅为本地内部测试证书忽略信任错误；正式公开域名仍须使用可信证书。

## 合同修正与追溯

| 来源 | #93 实现和验收 |
| --- | --- |
| #69 AC61–63；ADR 0014/0015 | Vite 同源代理、Caddy 可运行配置、deep link 与 callback 优先级、外部 issuer 矩阵、独立构建检查 |
| #69 AC08/AC13；`CONTEXT.md` Customer username；ADR 0016 | `CustomerParameterConfiguration` 与共享 `CustomerForm` 均使用 `^[a-z0-9](?:[a-z0-9._-]{1,62}[a-z0-9])$`；MockMvc 和前端单测覆盖大小写、点、首尾符号及 3/64/65 长度边界 |
| #69 AC07/AC11 输入保真 | 新建表单不裁剪 displayName；email 与 displayName 原样校验、提交和存储 |
| #69 AC03/AC55 | Sample 种子用户名为 `summer.demo`；三个 Customer 模式从各自列表进入 `/customer/detail/:username`，保留查询参数和返回来源；Drawer 显示六维取舍与模式入口，Modal/Page 保留各自说明 |
| #69 AC41–45；ADR 0015 | 401 后仅保存白名单内的表单草稿与 Modal/Drawer 模式，重新登录后恢复编辑且不自动重放写请求；短会话重新登录和内存 Token 边界由真实浏览器验证 |
| #69 AC59 | 390px 真正完成 Drawer 创建、Modal 编辑、Page 键盘编辑、详情删除；断言首错聚焦、Tab 焦点锁定、Esc/遮罩确认和无横向溢出 |
| #69 AC63 | 同一 Caddy 配置下以公开 HTTPS origin 配置真实 Spring，断言 discovery 中所有 HTTP URL、授权 callback、RP logout、Secure Cookie、浏览器请求和重定向均不指向内部 origin |
| #70 TS-QA | 后端、前端、模块边界、真实 PostgreSQL 浏览器和静态代理各自报告，不互相替代 |

## 三种交互模式对比

| 模式 | 操作效率 | 列表上下文 | 表单容量 | 390px 窄屏 | 键盘与焦点 | 导航与分享 |
| --- | --- | --- | --- | --- | --- | --- |
| Drawer | 同页打开，适合短表单 | 关闭后保留筛选与分页 | 侧边宽度有限 | 抽屉铺满可用宽度 | 自动聚焦；脏草稿离开确认 | 列表 URL 保留状态，详情使用统一 username 深链接 |
| Modal | 同页居中处理，适合短任务 | 遮罩下仍能辨认列表 | 空间最有限 | 宽度随视口收缩 | Tab 焦点锁定；Esc/遮罩与脏草稿确认 | 列表 URL 保留状态，详情使用统一 username 深链接 |
| Page | 独立页面，适合更长表单 | 离开列表但返回时恢复完整 URL | 可用空间最大 | 表单卡片收缩，无页面横向溢出 | 键盘提交、首错聚焦与导航拦截 | 创建/编辑路由可直达和刷新；`from` 保留来源 |

三个模式共用 `CustomerForm`、Customer API、username 校验和错误映射；选择取决于
表单长度、列表参照需求与是否需要直接分享编辑入口。以上是实现行为与浏览器
验收观察，非用户绩效量化结论。

## 验收证据

2026-09-30 在包含 #91 的 `summer4` 基线 `ce9547f` 上验证：

| 门禁 | 结果 |
| --- | --- |
| `./gradlew check :summer-sample:bootJar --rerun-tasks` | 142 tests，0 failure/error/skipped；执行 `verifyModuleBoundaries`、`ModulithArchitectureTest`、`summer-security-autoconfigure:test`；Gradle 未调用 npm/Yarn，JAR 不含前端 dist |
| `yarn test`、`typecheck`、`lint`、`lint:style`、`build` | 19 tests，均通过；lint 0 error，40 条官方示例基线 warning |
| `yarn test:proxy`、`test:proxy:production` | Vite 与 Caddy 各 12/12 条真实 HTTP 分流通过，包括 callback、POST login、SPA deep link |
| `yarn test:mock-boundary` | 官方示例 Mock 开关有效；Summer API 始终走后端 |
| `test:e2e:auth`、`recovery`、`customer`、`delete`、`customer-create`、`customer-edit`、`customer-modal`、`customer-page`、`quality` | 真实 PostgreSQL + Spring + Mock 关闭的本地同源 Vite，九套浏览器脚本通过；含 OIDC PKCE、失败分类、无写请求重放、三种 Customer 模式、桌面/390px、控制台与网络、同源及 Token 存储检查 |
| `test:e2e:session-expiry` | 独立的 15 秒服务端 session 配置；等待服务端超时粒度后，新登录流程和原路径恢复通过 |
| `test:e2e:narrow`、`test:e2e:public-issuer` | 在本地 Caddy HTTPS + 真实 Spring/PostgreSQL 上验证 AC59/AC63；测试证书由 Caddy 内部 CA 提供，浏览器仅在本地忽略其信任错误 |

真实浏览器脚本在本地独立的 `127.0.0.1:5193` 与 `127.0.0.1:8093` 进程运行，
数据库是临时 PostgreSQL。受控 400/401/403/409/500 和网络故障由浏览器拦截，
正常 CRUD 与种子数据读取落在真实后端。`caddy:2` 容器测试使用构建后的 dist
及假后端，仅证明代理配置的路径分流；下述 HTTPS 补验则通过同一配置接入真实
Spring/PostgreSQL。测试脚本创建的 Customer 已清理。

## 审阅与发布边界

以 `ce9547f` 为固定审阅点，按仓库规矩、`CONTEXT.md`、ADR 0014/0015/0016/0023
检查了模块界线、公开 username 合同、OIDC 单 origin、会话与草稿存储边界；
再按 Issue #93 和 #69/#70 验收项核对路由、三模式、构建与部署测试。
`git diff --check` 无空白错误；标准轴和需求轴均未发现阻断项。
此次只提供部署配置与本地验收证据，未执行公开域名部署。实际发布时仍须验证
目标环境 DNS/TLS、反向代理、外部 issuer/redirect 和持久数据库迁移。

以 `c0e4c05` 集成基线重新执行完整 `./gradlew check :summer-sample:bootJar
--rerun-tasks`：34 份 JUnit 报告、167 tests、0 failure/error/skipped，模块边界任务
执行。前端 `yarn test` 为 19/19，typecheck、lint、stylelint、build 均通过，lint
仍为 0 error/40 条基线 warning；Vite/Caddy 代理各 12/12，Mock 边界通过。
重建后的 dist 在 Caddy 内部 CA 签发的本地 HTTPS 站点与真实 PostgreSQL Sample
上通过 `test:e2e:public-issuer` 和 `test:e2e:narrow`；数据库验收后仅余
`summer.demo` 种子。此前未处理转发头时，登录请求落在 HTTP 并得到 400；启用
`SERVER_FORWARD_HEADERS_STRATEGY=framework` 后复测通过。此证据证明公开 URL
传播与浏览器安全属性，不等同于公开 DNS 和受信任证书的生产部署验收。

### #93 补验审阅

补验固定点为已集成 #73/#78/#80/#81/#82/#84/#87 的 `c0e4c05`。

- **规范轴**：对照 `AGENTS.md`、`CONTEXT.md`、ADR 0014/0015/0016/0023、敏感信息输出和 Sample/UI 边界，无硬性违背。两份独立浏览器脚本有少量登录夹具重复（判断性的 Duplicated Code），保持各自可独立运行；没有复制业务表单或认证实现。
- **规格轴**：对照 #69 AC59/AC63 和 Issue #93，390px 流程实际提交 POST/PATCH/DELETE 并回读持久化，焦点与遮罩断言通过。公开 HTTPS 浏览器红灯定位到缺失的转发头处理配置，补齐部署指引后在真实 Spring/PostgreSQL 上通过。目标环境的公开 DNS 与受信任证书无法在本机证明，发布前仍需验收。

## 回滚

将 #93 的部署示例、Vite 代理配置和 Mock 开关作为一个独立变更回退，恢复上版
前端构建与反向代理配置；issuer、redirect 和 logout URI 必须随公开 origin 一起
原子恢复。username 规则回退会破坏本版已接受的点号、小写和首尾约束，发布前需
核对调用方与数据；Sample 的 `create-drop` 回滚只适用于可丢弃数据，真实持久
数据库由业务应用编制迁移和反向迁移。无 JWK/authorization 持久化的 Sample
重启会使旧会话和令牌失效，不能把此行为当正式撤销机制。
