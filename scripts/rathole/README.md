# Summer 与 rathole 配置下发

在 Summer 打开「系统管理 → 网络连接」，再选择「服务端」或「客户端」。两个菜单分别授权，页面内各自提供管理接口配置和转发配置，连接申请由服务端页面审核。此流程需要 Summer 1.0.1 的 MySQL 基线 和稳定的 `SUMMER_SECURITY_MASTER_KEY`，集群中的 Summer 节点使用同一密钥。

## 管理接口与隧道

服务端和客户端容器均提供 `PUT /v1/config`。Summer 通过管理地址调用该接口，使用该连接管理密码派生的凭据认证。配置包含运行角色、状态和版本。相同版本和内容可重复下发，旧版本会被拒绝。容器继续使用 rathole WebSocket 传输业务流量。

- **管理地址**用于 Summer 下发配置。在连接页面填写 Summer 可访问的 HTTP(S) 源地址即可，例如本机的 `http://127.0.0.1:8233` 或同一 Docker 网络内的 `http://rathole-server:8443`。远程部署时通过 HTTPS 提供接口，并限制到 Summer 可访问的管理网络。
- **WebSocket 地址**用于客户端连接服务端，例如同一 Docker 网络内的 `ws://rathole-server:2333/rathole`。外部连接可由 Nginx 等反向代理在同一路径终止 TLS，并转发 WebSocket 升级请求到 rathole。

Summer 默认每 5 秒同步一次。管理配置使用的密码在 Summer 中加密保存，可在编辑管理接口时直接查看。旧版本保存的密码派生凭据仍可用于同步，重新填写管理密码后可查看。配置变化会重启对应 rathole 子进程。

Summer 停服或管理网络中断时，运行中的 rathole 服务端和客户端继续使用最后一次下发的配置，已批准的配对和转发持续有效。明确禁用、删除或修改规则后，对应变更在收到新配置时生效。rathole 容器重启后需要 Summer 重新下发配置。

## ECS 后端重启后的共享网络恢复

此项仅用于 Compose 项目 `summer`，其中 `rathole-message` 使用 `network_mode: service:summer-manage-server`。Docker 自动重启后端时，容器 ID 可以保持不变，但网络命名空间可能已改变。此时两个容器都显示运行中，外部访问 `/message` 却返回 502，Codex 运行时也会离线。

在 Linux 宿主机的本目录下，用管理员账号安装检查脚本和 systemd 单元。

```sh
install -m 755 systemd/summer-rathole-netns /usr/local/sbin/
install -m 644 systemd/summer-rathole-netns.service systemd/summer-rathole-netns.timer /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now summer-rathole-netns.timer
systemctl list-timers summer-rathole-netns.timer
```

检查约每 30 秒执行一次。后端健康、转发容器仍在运行、共享目标为当前后端且两个进程的网络命名空间不同时，脚本等 2 秒复核容器状态和 PID，只重启已确认的转发容器。手动停服和后端替换期间跳过修复。发布替换后端容器时，仍需按部署流程重建转发容器。

用 `journalctl -u summer-rathole-netns.service` 查看恢复记录。等待 Summer 重新下发规则后，到「Agent 管理 → 运行时管理」刷新并确认在线。停用自动检查可执行 `systemctl disable --now summer-rathole-netns.timer`，现有连接保持运行。

## 本机 Docker

在 Summer 仓库根目录构建镜像。脚本从相邻 rathole 仓库的 `v1.0.2` 标签提取源码，将 Summer Client 的 Rust 网络管理功能和 rathole 一起打进双架构镜像。可通过第一个参数传入 rathole 仓库路径。

```sh
sh scripts/rathole/build-image.sh
```

### 服务端

1. 在「服务管理」新增服务端。填写管理地址 `http://127.0.0.1:8233`、12–200 个字符的管理密码和监听地址 `0.0.0.0:2333`，再填写 WebSocket 地址并保存。同一 Docker 网络内可填写 `ws://rathole-server:2333/rathole`，跨主机时填写客户端容器能访问的 WebSocket 地址。需要暂停服务时，在编辑弹窗取消勾选「启用监听」并保存，原地址可在恢复时继续使用。
2. 在服务端宿主机执行以下 Bash 命令。提示时输入与 Summer 中一致的管理密码。

   ```bash
   IFS= read -r -s -p '服务端管理密码 ' RATHOLE_MANAGEMENT_PASSWORD
   export RATHOLE_MANAGEMENT_PASSWORD
   docker compose -f scripts/rathole/compose.yaml up -d
   unset RATHOLE_MANAGEMENT_PASSWORD
   ```

Compose 默认向宿主环回发布 2333 和 8233。可用 `RATHOLE_WS_PORT` 和 `RATHOLE_MANAGEMENT_PORT` 修改宿主端口。要让宿主访问服务端的转发端口，在容器启动时同时发布该端口，例如 `127.0.0.1:5202:5202`。

### 两个 Summer 实例之间配对

客户端容器的管理地址登记在本机 Summer，例如 `http://127.0.0.1:8234`。远端 Summer 继续管理远端服务端，服务端转发配置中的 WebSocket 地址必须与客户端填写的完整 `wss://` 地址一致。

在本机 Summer 的 `summer.sample.rathole.pairing-origins` 中填写允许联系的远端 HTTPS 源，例如 `https://summer.abluepoint.com`。若端口不是 443，也要填写端口。

在本机「配对管理」发起申请，填写客户端名称、用途和远端 WebSocket 地址。服务端管理员在服务端的「配对管理」直接批准。批准后，客户端在「转发规则」填写业务目标，服务端在「转发规则」选择配对客户端并填写监听地址。双方使用同名、同协议的规则，各自保存即生效。规则可提前保存，配对启用后即可转发。两边均可禁用或删除配对，禁用时保留规则。

命令行部署以本机 Summer 为 `--summer-url`，将 `--server-id` 换成 `--remote-url wss://summer.abluepoint.com/message`，管理地址仍填写本机客户端的管理地址。

### 客户端

#### 通过脚本部署

此一次性部署脚本使用 Python 3，运行中的容器只使用 Rust。请先准备 `abluepoint/rathole-summer:v1.0.2-client-0.5.0`。`SUMMER_ACCESS_TOKEN` 使用有客户端查看、管理和转发权限的访问令牌。`RATHOLE_MANAGEMENT_PASSWORD` 是这条客户端连接的管理密码。可以预设这两个环境变量，或让脚本在终端分别输入。

```bash
python3 scripts/rathole/deploy-client.py \
  --summer-url https://summer.example.com \
  --server-id '替换为服务端UUID' \
  --name edge-b \
  --purpose '访问门店管理系统' \
  --management-url https://edge-b-mgmt.example.com \
  --local-address host.docker.internal:8080
```

服务端 ID 可从 Summer 的 `GET /api/v1/platform/rathole-connections/clients/server-options` 查询。让客户端主机的 HTTPS 反代把 `/v1/config` 转发到 `127.0.0.1:8234`。可用 `--management-port` 改变宿主机端口。同宿主机使用 Docker 网络内的服务端域名时，追加 `--network rathole-dev_default`。业务也在容器内时，将本地目标填为同一网络内的服务名和端口。

脚本登记客户端、保存本机转发规则、启动容器并显示申请提交状态。服务端管理员在 Summer 直接批准，并保存与客户端同名、同协议的转发规则。可用 `--rule-name` 指定名称，默认 `default`。同参数重跑会复用已有记录和容器。等待超时可在修正管理地址或网络后用原命令重试。遇到 HTTP 401 时，核对 Summer 保存的管理密码与容器启动密码，修正后再试。

#### 手动部署

在「管理接口配置」新增客户端，填写管理地址和客户端自己的管理密码。在「配对管理」选择服务端并填写名称和用途，在「转发规则」填写协议与客户端容器可达的本地目标。宿主同机测试用管理地址 `http://127.0.0.1:8234`，跨主机时填写 Summer 可访问的 HTTPS 管理源地址，反代 `/v1/config` 到客户端的管理端口。

```bash
IFS= read -r -s -p '客户端管理密码 ' RATHOLE_MANAGEMENT_PASSWORD
export RATHOLE_MANAGEMENT_PASSWORD
docker run -d --name rathole-client --restart unless-stopped \
  --read-only --tmpfs /tmp:mode=1777 -p 127.0.0.1:8234:8234 \
  --env RATHOLE_MANAGEMENT_PASSWORD \
  abluepoint/rathole-summer:v1.0.2-client-0.5.0 \
  --mode client --manage-listen 0.0.0.0:8234
unset RATHOLE_MANAGEMENT_PASSWORD
docker logs rathole-client
```

同一宿主机的客户端若要访问 Compose 中的 `rathole-server` 名称，启动时添加 `--network rathole-dev_default`。在服务端页面的「配对管理」批准申请。若同一 Docker 网络中的容器需要访问转发端口，在服务端转发规则中使用监听 IP `0.0.0.0`，用 `rathole-server:转发端口` 访问。

### 迁移已有连接

在相应页面的「管理接口配置」保存管理地址和新密码，再使用上述方式以同一个密码重建对应容器。V240 保留已批准的配对，并把两端已有的转发迁移为同名 `default` 规则。先将两边 Summer 都升级到 1.0.1，再验证转发。已运行的部署可以继续用原令牌和 `--token-file`，也可以按各自的维护时间切换到密码方式。

## 查看连接日志

使用 Compose 的 `logs -f rathole-server` 或 `docker logs <客户端容器名>` 查看日志。Summer 列表显示管理地址、下发结果与最近成功时间。控制通道和握手的重复失败按 30 秒窗口汇总。需要查看每次数据通道重试时，可为容器设置 `RUST_LOG=info,rathole::client=debug,rathole::server=debug`。
