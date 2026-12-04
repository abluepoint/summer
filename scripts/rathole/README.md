# Summer 与 rathole 配置下发

在 Summer 打开「系统管理 → 网络连接」，再选择「服务端」或「客户端」。两个菜单分别授权，页面内各自提供管理接口配置和转发配置，连接申请由服务端页面审核。此布局需要 MySQL V226 和稳定的 `SUMMER_SECURITY_MASTER_KEY`，集群中的 Summer 节点使用同一密钥。

## 管理接口与隧道

服务端和客户端容器均提供 `PUT /v1/config`。Summer 通过管理地址调用该接口，使用该连接管理密码派生的凭据认证。配置包含运行角色、状态和版本。相同版本和内容可重复下发，旧版本会被拒绝。容器继续使用 rathole WebSocket 传输业务流量。

- **管理地址**用于 Summer 下发配置，例如本机的 `http://127.0.0.1:8233`。远程部署时通过 HTTPS 提供接口，并限制到 Summer 可访问的管理网络。将地址加入 Summer 的 `summer.sample.rathole.management-origins` 允许列表，多个地址以逗号分隔。本机默认是 8233 和 8234。
- **WebSocket 地址**用于客户端连接服务端，例如同一 Docker 网络内的 `ws://rathole-server:2333/rathole`。外部连接可由 Nginx 等反向代理在同一路径终止 TLS，并转发 WebSocket 升级请求到 rathole。

Summer 默认每 5 秒同步一次。客户端保存转发配置且管理接口成功接收配置后，Summer 建立待审核申请，并把 15 分钟有效的八位配对码下发到客户端日志。审核批准后，双方管理接口会收到可运行配置。配置变化会重启对应 rathole 子进程。容器超过 60 秒未收到有效配置时停止子进程，收到配置后恢复。

## 本机 Docker

在 Summer 仓库根目录构建镜像。脚本从相邻的 rathole 仓库提取已验证的 WebSocket 提交 `774a480ab8b73356c4356248150b1fad0ec8d75e`，应用日志补丁，并打包部署代理。可通过第一个参数传入 rathole 仓库路径。

```sh
sh scripts/rathole/build-image.sh
```

### 服务端

1. 在「管理接口配置」新增服务端，填写管理地址 `http://127.0.0.1:8233` 和 12–200 个字符的管理密码。再到「转发配置」填写监听地址 `0.0.0.0:2333`，同一 Docker 网络内的 WebSocket 地址填写 `ws://rathole-server:2333/rathole`。跨主机时填写客户端容器能访问的 WebSocket 地址。
2. 在服务端宿主机执行以下 Bash 命令。提示时输入与 Summer 中一致的管理密码。

   ```bash
   IFS= read -r -s -p '服务端管理密码 ' RATHOLE_MANAGEMENT_PASSWORD
   export RATHOLE_MANAGEMENT_PASSWORD
   docker compose -f scripts/rathole/compose.yaml up -d
   unset RATHOLE_MANAGEMENT_PASSWORD
   ```

Compose 默认向宿主环回发布 2333 和 8233。可用 `RATHOLE_WS_PORT` 和 `RATHOLE_MANAGEMENT_PORT` 修改宿主端口。要让宿主访问经审核的转发端口，在容器启动时同时发布该端口，例如 `127.0.0.1:5202:5202`。

### 客户端

在「管理接口配置」新增客户端，填写管理地址和客户端自己的管理密码。在「转发配置」选择服务端和转发协议，填写客户端容器可达的本地目标。宿主同机测试用管理地址 `http://127.0.0.1:8234`，跨主机时填写 Summer 可访问的 HTTPS 管理源地址，反代 `/v1/config` 到客户端的管理端口。

```bash
IFS= read -r -s -p '客户端管理密码 ' RATHOLE_MANAGEMENT_PASSWORD
export RATHOLE_MANAGEMENT_PASSWORD
docker run -d --name rathole-client --restart unless-stopped \
  --read-only --tmpfs /tmp:mode=1777 -p 127.0.0.1:8234:8234 \
  --env RATHOLE_MANAGEMENT_PASSWORD \
  abluepoint/rathole-summer:0.5.0-774a480-push.2 \
  --mode client --manage-listen 0.0.0.0:8234
unset RATHOLE_MANAGEMENT_PASSWORD
docker logs rathole-client
```

同一宿主机的客户端若要访问 Compose 中的 `rathole-server` 名称，启动时添加 `--network rathole-dev_default`。在服务端页面的「连接申请与审核」输入客户端日志里的配对码并批准。若同一 Docker 网络中的容器需要访问转发端口，审核时填写监听 IP `0.0.0.0`，用 `rathole-server:转发端口` 访问。

### 迁移已有连接

在相应页面的「管理接口配置」保存管理地址和新密码，再使用上述方式以同一个密码重建对应容器。转发配置和已批准的配对会保留。已运行的部署可以继续用原令牌和 `--token-file`，也可以按各自的维护时间切换到密码方式。

## 查看连接日志

使用 Compose 的 `logs -f rathole-server` 或 `docker logs <客户端容器名>` 查看日志。Summer 列表显示管理地址、下发结果与最近成功时间。控制通道和握手的重复失败按 30 秒窗口汇总。需要查看每次数据通道重试时，可为容器设置 `RUST_LOG=info,rathole::client=debug,rathole::server=debug`。
