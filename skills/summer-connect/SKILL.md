---
name: summer-connect
description: Connect the local Codex App Server to an authorized Summer tenant and verify it in Agent Execution. Use for initial setup, credential rotation, or troubleshooting an existing HTTPS/SSE or rathole connection.
---

# Connect a local agent to Summer

Use the target Summer tenant and approved local workspace. In 「Agent 管理 → 运行时管理」, open the existing Codex App Server connection or create one when requested. Copy the complete 「接入地址」 and confirm the runtime ID. Ask the user to enter the generated credential at the local terminal prompt. Keep credentials out of chat, command arguments, and logs.

Use Python 3.9 or later on the machine running Codex. Resolve the installed Codex executable with `command -v codex`, verify it with `codex --version`, and use its absolute path. Keep each runtime's configuration in its own private directory (mode `0700`). The helper writes the configuration file with mode `0600`.

## Save the runtime credential

Set `SKILL_DIR` to the installed skill directory, `CONFIG` to the private configuration file path, `CHECK_IN_URL` to the copied address, and `WORKSPACE` to the approved absolute workspace path. Reuse an existing private runtime configuration when available.

```sh
python3 "$SKILL_DIR/scripts/connect.py" --config "$CONFIG" \
  configure "$CHECK_IN_URL" --workspace "$WORKSPACE"
```

If the user authorizes credential rotation, use 「更新接入凭据」 for the same runtime, then run `configure` with `--replace` and restart its existing process. The previous credential stops working after rotation.

## Start the configured connection

**HTTPS/SSE.** For a deployment that enables SSE, set `CODEX` to the verified executable path and start the connection with the local service manager or in a foreground terminal. Supply additional approved roots with repeated `--execute-root` flags. Use `--ca-file` for a private CA.

```sh
python3 "$SKILL_DIR/scripts/connect.py" --config "$CONFIG" \
  report --watch --sse --codex "$CODEX" --execute-root "$WORKSPACE"
```

**rathole.** For a tenant with an approved pair and an existing TCP forwarding rule, select the pair and rule under 「运行时管理」. A direct connection from Summer on the same host can use the registered loopback address. Set `PORT` to the local bridge port in that address or the rule's local target. The bridge listens on `127.0.0.1`.

```sh
python3 "$SKILL_DIR/scripts/rathole_bridge.py" --direct --port "$PORT" \
  --runtime-config "$CONFIG" --codex "$CODEX" --execute-root "$WORKSPACE"
```

For a managed connection that provisions its forwarding rule on startup, replace `--direct` with `--report-url` and the same runtime's `/app-server-forward` URL. For a statically configured bridge with a shared key, use `--key-file` with the deployment's private key file. Use one process per runtime and preserve its existing Codex home if it uses a non-default location.

## Optional project files and sync

Use the separate Summer Client for file access and synchronization. Project folder selection alone does not enable transfers. Keep desktop configuration and credentials outside all granted roots. The project file agent uses the runtime credential. Repository sync requires the authorized user's file permissions and a separate private credential.

Only on explicit opt-in, append `--upload-after-turn "$CLIENT" "$SYNC_CONFIG"` to the bridge or watched HTTPS report command. Use the absolute Summer Client executable and an upload-only config. Preview the transfer first with `"$CLIENT" plan "$SYNC_CONFIG"`. Only a successful turn started through this connection in that exact working directory triggers a background upload. Do not run the watcher against the same profile at the same time. Restart the connector after configuration changes when it is idle.

## Verify from Summer

Refresh 「运行时管理」 in the target tenant and check the same runtime's online state. For HTTPS/SSE, confirm a successful `204` check-in and an active execution channel. For rathole, check the approved pair, matching bridge port, and runtime online state after the bridge authenticates. Then open 「Agent 管理 → Agent 执行」 and check that the same runtime and allowed project appear. Submit a test instruction only when requested.
