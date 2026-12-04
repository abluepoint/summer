package com.abluepoint.summer.sample.connection;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.validate.FieldValues;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/platform/rathole-connections")
class RatholeRoleConfigurationController {
    private final RatholeConnections connections;

    RatholeRoleConfigurationController(RatholeConnections connections) {
        this.connections = connections;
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
    ResponseEntity<RatholeConnections.Deployment> createServer(FieldValues fields) {
        return deployment(connections.createServer(text(fields, "name"), null, null, false,
                text(fields, "managementUrl"), text(fields, "password")));
    }

    @PutMapping("/servers/{id}/management")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    @Field(param = "name", style = "ratholeName")
    @Field(param = "managementUrl", style = "ratholeUrl")
    @Field(param = "token", required = false, style = "ratholeDeploymentToken")
    @Field(param = "password", required = false, style = "ratholeManagementPassword")
    Map<String, String> serverManagement(FieldValues fields) {
        return management(fields, true);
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

    @PutMapping("/servers/{id}/forwarding")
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

    @PutMapping("/clients/{id}/forwarding")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    @Field(param = "serverId", style = "ratholeId")
    @Field(param = "localAddress", style = "ratholeAddress")
    @Field(param = "protocol", style = "ratholeProtocol")
    Map<String, String> clientForwarding(FieldValues fields) {
        String id = text(fields, "id");
        connections.updateClientForwarding(id, fields.get("version", Long.class), text(fields, "serverId"),
                text(fields, "localAddress"), text(fields, "protocol"));
        return Map.of("id", id);
    }

    @PostMapping("/clients/{id}/forwarding/reapply")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    Map<String, String> reapply(FieldValues fields) {
        String id = text(fields, "id");
        connections.reapply(id, fields.get("version", Long.class));
        return Map.of("id", id);
    }

    @PostMapping("/servers/reviews/{id}")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    @Field(param = "decision", style = "ratholeDecision")
    @Field(param = "token", required = false, style = "ratholePairingCode")
    @Field(param = "forwardHost", required = false, style = "ratholeForwardHost")
    @Field(param = "forwardPort", required = false, style = "ratholePort")
    Map<String, String> review(FieldValues fields, Authentication actor) {
        String id = text(fields, "id");
        connections.review(id, fields.get("version", Long.class), text(fields, "decision"), text(fields, "token"),
                text(fields, "forwardHost"), fields.get("forwardPort", Integer.class), actor.getName());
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

    private static String text(FieldValues fields, String key) { return fields.get(key, String.class); }
}
