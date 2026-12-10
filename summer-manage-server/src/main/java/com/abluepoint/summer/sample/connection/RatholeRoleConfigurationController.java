package com.abluepoint.summer.sample.connection;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.validate.FieldValues;
import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/platform/rathole-connections")
class RatholeRoleConfigurationController {
    private static final String SERVER_FORWARDING = "/servers/{id}/forwarding";
    private final RatholeConnections connections;
    private final RatholePeerOrigins peers;
    private final BusinessResourceAccess access;

    RatholeRoleConfigurationController(RatholeConnections connections, RatholePeerOrigins peers, BusinessResourceAccess access) {
        this.connections = connections;
        this.peers = peers;
        this.access = access;
    }

    @GetMapping("/servers")
    List<RatholeConnections.Server> servers() {
        return connections.servers();
    }

    @GetMapping("/clients")
    List<RatholeConnections.Client> clients() {
        return connections.clients();
    }

    @GetMapping("/clients/server-options")
    List<RatholeConnections.ServerOption> serverOptions() {
        return connections.serverOptions();
    }

    @GetMapping("/servers/reviews")
    List<RatholeConnections.ReviewRequest> reviews() {
        return connections.reviewRequests();
    }

    @PostMapping("/servers/management")
    @Field(param = "name", style = "ratholeName")
    @Field(param = "managementUrl", style = "ratholeUrl")
    @Field(param = "password", required = false, style = "ratholeManagementPassword")
    @Field(param = "listenAddress", required = false, style = "ratholeAddress")
    @Field(param = "remoteUrl", required = false, style = "ratholeUrl")
    @Field(param = "enabled", required = false, style = "ratholeEnabled")
    ResponseEntity<RatholeConnections.Deployment> createServer(FieldValues fields) {
        boolean enabled = Boolean.TRUE.equals(serverListener(fields));
        return deployment(connections.createServer(text(fields, "name"), text(fields, "listenAddress"), text(fields, "remoteUrl"), enabled,
                text(fields, "managementUrl"), text(fields, "password")));
    }

    @PutMapping("/servers/{id}/management")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    @Field(param = "name", style = "ratholeName")
    @Field(param = "managementUrl", style = "ratholeUrl")
    @Field(param = "token", required = false, style = "ratholeDeploymentToken")
    @Field(param = "password", required = false, style = "ratholeManagementPassword")
    @Field(param = "listenAddress", required = false, style = "ratholeAddress")
    @Field(param = "remoteUrl", required = false, style = "ratholeUrl")
    @Field(param = "enabled", required = false, style = "ratholeEnabled")
    Map<String, String> serverManagement(FieldValues fields) {
        Boolean enabled = serverListener(fields);
        if (enabled == null) return management(fields, true);
        String id = text(fields, "id");
        connections.updateServer(id, fields.get("version", Long.class), text(fields, "name"),
                text(fields, "listenAddress"), text(fields, "remoteUrl"), enabled,
                text(fields, "managementUrl"), text(fields, "token"), text(fields, "password"));
        return Map.of("id", id);
    }

    @PostMapping("/servers/{id}/management/token")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    ResponseEntity<RatholeConnections.Deployment> rotateServer(FieldValues fields) {
        return deployment(connections.rotateManagementToken(true, text(fields, "id"), fields.get("version", Long.class)));
    }

    @PostMapping("/clients/management")
    @Field(param = "name", style = "ratholeName")
    @Field(param = "managementUrl", style = "ratholeUrl")
    @Field(param = "password", required = false, style = "ratholeManagementPassword")
    ResponseEntity<RatholeConnections.Deployment> createClient(FieldValues fields) {
        return deployment(connections.createClient(null, text(fields, "name"), null, null,
                text(fields, "managementUrl"), text(fields, "password")));
    }

    @PutMapping("/clients/{id}/management")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    @Field(param = "name", style = "ratholeName")
    @Field(param = "managementUrl", style = "ratholeUrl")
    @Field(param = "token", required = false, style = "ratholeDeploymentToken")
    @Field(param = "password", required = false, style = "ratholeManagementPassword")
    Map<String, String> clientManagement(FieldValues fields) {
        return management(fields, false);
    }

    @PostMapping("/clients/{id}/management/token")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    ResponseEntity<RatholeConnections.Deployment> rotateClient(FieldValues fields) {
        return deployment(connections.rotateManagementToken(false, text(fields, "id"), fields.get("version", Long.class)));
    }

    @PutMapping(SERVER_FORWARDING)
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    @Field(param = "listenAddress", style = "ratholeAddress")
    @Field(param = "remoteUrl", style = "ratholeUrl")
    @Field(param = "enabled", style = "ratholeEnabled")
    Map<String, String> serverForwarding(FieldValues fields) {
        String id = text(fields, "id");
        connections.updateServerForwarding(id, fields.get("version", Long.class), text(fields, "listenAddress"),
                text(fields, "remoteUrl"), fields.get("enabled", Boolean.class));
        return Map.of("id", id);
    }

    @PostMapping("/clients/{id}/pairing")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    @Field(param = "serverId", required = false, style = "ratholeId")
    @Field(param = "remoteUrl", required = false, style = "ratholeUrl")
    @Field(param = "name", style = "ratholeName")
    @Field(param = "purpose", style = "ratholePurpose")
    Map<String, String> apply(FieldValues fields) {
        String remoteUrl = text(fields, "remoteUrl");
        if (remoteUrl != null) peers.endpoint(remoteUrl);
        connections.applyPair(text(fields, "id"), fields.get("version", Long.class), text(fields, "serverId"), remoteUrl,
                text(fields, "name"), text(fields, "purpose"));
        return id(fields);
    }

    @PostMapping("/clients/{id}/pairing/reapply")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    Map<String, String> reapply(FieldValues fields) {
        connections.reapply(text(fields, "id"), fields.get("version", Long.class));
        return id(fields);
    }

    @PutMapping("/clients/{id}/pairing")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    @Field(param = "decision", style = "ratholePairAction")
    Map<String, String> clientPairState(FieldValues fields) {
        connections.changeClientPair(text(fields, "id"), fields.get("version", Long.class), text(fields, "decision"));
        return id(fields);
    }

    @DeleteMapping("/servers/{id}/management")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    Map<String, String> deleteManagementServer(FieldValues fields) {
        connections.deleteManagement(true, text(fields, "id"), fields.get("version", Long.class));
        return id(fields);
    }

    @DeleteMapping("/clients/{id}/management")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    Map<String, String> deleteManagementClient(FieldValues fields) {
        connections.deleteManagement(false, text(fields, "id"), fields.get("version", Long.class));
        return id(fields);
    }

    @PostMapping("/servers/{id}/management/password")
    @Field(param = "id", style = "ratholeId")
    ResponseEntity<RatholeConnections.ManagementPassword> passwordServer(FieldValues fields) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(connections.managementPassword(true, text(fields, "id")));
    }

    @PostMapping("/clients/{id}/management/password")
    @Field(param = "id", style = "ratholeId")
    ResponseEntity<RatholeConnections.ManagementPassword> passwordClient(FieldValues fields) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(connections.managementPassword(false, text(fields, "id")));
    }

    @GetMapping("/servers/forwards")
    @Field(param = "appServerOnly", required = false, style = "ratholeEnabled")
    List<RatholeConnections.Forward> forwardsServer(FieldValues fields) {
        return Boolean.TRUE.equals(fields.get("appServerOnly", Boolean.class))
                ? connections.appServerForwardOptions() : connections.forwards(true);
    }

    @GetMapping("/clients/forwards")
    List<RatholeConnections.Forward> forwardsClient(FieldValues fields) {
        return connections.forwards(false);
    }

    @PostMapping("/servers/{id}/forwards")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "pairId", required = false, style = "ratholeId")
    @Field(param = "name", style = "ratholeForwardName")
    @Field(param = "protocol", style = "ratholeProtocol")
    @Field(param = "address", style = "ratholeAddress")
    @Field(param = "remark", required = false, style = "ratholeForwardRemark")
    Map<String, String> createForwardServer(FieldValues fields) {
        return saveForward(true, fields, null, null);
    }

    @PostMapping("/clients/{id}/forwards")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "pairId", required = false, style = "ratholeId")
    @Field(param = "name", style = "ratholeForwardName")
    @Field(param = "protocol", style = "ratholeProtocol")
    @Field(param = "address", style = "ratholeAddress")
    Map<String, String> createForwardClient(FieldValues fields) {
        return saveForward(false, fields, null, null);
    }

    @PutMapping("/servers/{id}/forwards/{forwardId}")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "forwardId", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    @Field(param = "pairId", required = false, style = "ratholeId")
    @Field(param = "name", style = "ratholeForwardName")
    @Field(param = "protocol", style = "ratholeProtocol")
    @Field(param = "address", style = "ratholeAddress")
    @Field(param = "remark", required = false, style = "ratholeForwardRemark")
    Map<String, String> updateForwardServer(FieldValues fields) {
        return saveForward(true, fields, text(fields, "forwardId"), fields.get("version", Long.class));
    }

    @PutMapping("/clients/{id}/forwards/{forwardId}")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "forwardId", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    @Field(param = "pairId", required = false, style = "ratholeId")
    @Field(param = "name", style = "ratholeForwardName")
    @Field(param = "protocol", style = "ratholeProtocol")
    @Field(param = "address", style = "ratholeAddress")
    Map<String, String> updateForwardClient(FieldValues fields) {
        return saveForward(false, fields, text(fields, "forwardId"), fields.get("version", Long.class));
    }

    @DeleteMapping("/servers/{id}/forwards/{forwardId}")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "forwardId", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    Map<String, String> deleteForwardServer(FieldValues fields) {
        String forwardId = text(fields, "forwardId");
        connections.deleteForward(true, text(fields, "id"), forwardId, fields.get("version", Long.class));
        return Map.of("id", forwardId);
    }

    @DeleteMapping("/clients/{id}/forwards/{forwardId}")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "forwardId", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    Map<String, String> deleteForwardClient(FieldValues fields) {
        String forwardId = text(fields, "forwardId");
        connections.deleteForward(false, text(fields, "id"), forwardId, fields.get("version", Long.class));
        return Map.of("id", forwardId);
    }

    private Map<String, String> saveForward(boolean server, FieldValues fields, String forwardId, Long version) {
        String pair = text(fields, "pairId");
        if (server && pair == null) throw ConnectionError.INVALID.message("请选择配对客户端");
        return Map.of("id", connections.saveForward(server, text(fields, "id"), forwardId, version, pair,
                text(fields, "name"), text(fields, "protocol"), text(fields, "address"),
                server ? text(fields, "remark") : null));
    }

    private static Map<String, String> id(FieldValues fields) { return Map.of("id", text(fields, "id")); }

    @PostMapping("/servers/reviews/{id}")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    @Field(param = "decision", style = "ratholeDecision")
    Map<String, String> review(FieldValues fields, Authentication actor) {
        String id = text(fields, "id");
        connections.review(id, fields.get("version", Long.class), text(fields, "decision"), actor.getName());
        return Map.of("id", id);
    }

    private static ResponseEntity<RatholeConnections.Deployment> deployment(RatholeConnections.Deployment value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    private Map<String, String> management(FieldValues fields, boolean server) {
        String id = text(fields, "id");
        connections.updateManagement(server, id, fields.get("version", Long.class), text(fields, "name"),
                text(fields, "managementUrl"), text(fields, "token"), text(fields, "password"));
        return Map.of("id", id);
    }

    private Boolean serverListener(FieldValues fields) {
        String listen = text(fields, "listenAddress");
        String remote = text(fields, "remoteUrl");
        Boolean enabled = fields.get("enabled", Boolean.class);
        if (listen == null && remote == null && enabled == null) return null;
        if (listen == null || remote == null || enabled == null)
            throw ConnectionError.INVALID.message("请同时填写监听地址、WebSocket 地址和启用状态");
        if (!access.requireHttp(Domain.platform(), SecurityContextHolder.getContext().getAuthentication(), "PUT",
                "/api/v1/platform/rathole-connections" + SERVER_FORWARDING, "platform.capabilities.write"))
            throw new AccessDeniedException("配置服务端监听需要转发配置权限");
        return enabled;
    }

    private static String text(FieldValues fields, String key) { return fields.get(key, String.class); }
}
