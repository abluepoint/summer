package com.abluepoint.summer.sample.connection;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.validate.FieldValues;
import com.abluepoint.summer.mvc.validate.Style;
import com.abluepoint.summer.mvc.validate.Styles;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/platform/rathole-connections")
class RatholeConnectionController {
    private final RatholeConnections connections;

    RatholeConnectionController(RatholeConnections connections) {
        this.connections = connections;
    }

    @GetMapping
    RatholeConnections.Inventory list() {
        return connections.inventory();
    }

    @PostMapping("/servers")
    @Field(param = "name", style = "ratholeName")
    @Field(param = "listenAddress", style = "ratholeAddress")
    @Field(param = "remoteUrl", style = "ratholeUrl")
    @Field(param = "enabled", style = "ratholeEnabled")
    @Field(param = "managementUrl", style = "ratholeUrl")
    ResponseEntity<RatholeConnections.Deployment> createServer(FieldValues fields) {
        return deployment(connections.createServer(fields.get("name", String.class), fields.get("listenAddress", String.class),
                fields.get("remoteUrl", String.class), fields.get("enabled", Boolean.class),
                fields.get("managementUrl", String.class)));
    }

    @PutMapping("/servers/{id}")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    @Field(param = "name", style = "ratholeName")
    @Field(param = "listenAddress", style = "ratholeAddress")
    @Field(param = "remoteUrl", style = "ratholeUrl")
    @Field(param = "enabled", style = "ratholeEnabled")
    @Field(param = "managementUrl", required = false, style = "ratholeUrl")
    @Field(param = "token", required = false, style = "ratholeDeploymentToken")
    Map<String, String> updateServer(FieldValues fields) {
        connections.updateServer(fields.get("id", String.class), fields.get("version", Long.class),
                fields.get("name", String.class), fields.get("listenAddress", String.class),
                fields.get("remoteUrl", String.class), fields.get("enabled", Boolean.class),
                fields.get("managementUrl", String.class), fields.get("token", String.class));
        return Map.of("id", fields.get("id", String.class));
    }

    @PostMapping("/clients")
    @Field(param = "serverId", style = "ratholeId")
    @Field(param = "name", style = "ratholeName")
    @Field(param = "localAddress", style = "ratholeAddress")
    @Field(param = "protocol", style = "ratholeProtocol")
    @Field(param = "managementUrl", style = "ratholeUrl")
    ResponseEntity<RatholeConnections.Deployment> createClient(FieldValues fields) {
        return deployment(connections.createClient(fields.get("serverId", String.class), fields.get("name", String.class),
                fields.get("localAddress", String.class), fields.get("protocol", String.class),
                fields.get("managementUrl", String.class)));
    }

    @PutMapping("/clients/{id}")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    @Field(param = "serverId", style = "ratholeId")
    @Field(param = "name", style = "ratholeName")
    @Field(param = "localAddress", style = "ratholeAddress")
    @Field(param = "protocol", style = "ratholeProtocol")
    @Field(param = "managementUrl", required = false, style = "ratholeUrl")
    @Field(param = "token", required = false, style = "ratholeDeploymentToken")
    Map<String, String> updateClient(FieldValues fields) {
        connections.updateClient(fields.get("id", String.class), fields.get("version", Long.class),
                fields.get("serverId", String.class), fields.get("name", String.class),
                fields.get("localAddress", String.class), fields.get("protocol", String.class),
                fields.get("managementUrl", String.class), fields.get("token", String.class));
        return Map.of("id", fields.get("id", String.class));
    }

    @PostMapping("/{endpoint}/{id}/deployment-token")
    @Field(param = "endpoint", style = "ratholeEndpoint")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    ResponseEntity<RatholeConnections.Deployment> rotate(FieldValues fields) {
        return deployment(connections.rotate("servers".equals(fields.get("endpoint", String.class)),
                fields.get("id", String.class), fields.get("version", Long.class)));
    }

    @PostMapping("/clients/{id}/review")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "version", style = "ratholeVersion")
    @Field(param = "decision", style = "ratholeDecision")
    @Field(param = "token", required = false, style = "ratholePairingCode")
    @Field(param = "forwardHost", required = false, style = "ratholeForwardHost")
    @Field(param = "forwardPort", required = false, style = "ratholePort")
    Map<String, String> review(FieldValues fields, Authentication actor) {
        connections.review(fields.get("id", String.class), fields.get("version", Long.class),
                fields.get("decision", String.class), fields.get("token", String.class),
                fields.get("forwardHost", String.class), fields.get("forwardPort", Integer.class), actor.getName());
        return Map.of("id", fields.get("id", String.class));
    }

    private ResponseEntity<RatholeConnections.Deployment> deployment(RatholeConnections.Deployment value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}

@Configuration(proxyBeanMethods = false)
class RatholeConnectionFields {
    @Bean Style ratholeName() { return Styles.string().nonBlank().maxLength(100).build(); }
    @Bean Style ratholeAddress() { return Styles.string().nonBlank().maxLength(255).build(); }
    @Bean Style ratholeUrl() { return Styles.string().nonBlank().maxLength(512).build(); }
    @Bean Style ratholeEnabled() { return Styles.booleanValue().build(); }
    @Bean Style ratholeId() {
        return Styles.string().matches(Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"), "a deployment ID").build();
    }
    @Bean Style ratholeVersion() { return Styles.longValue().min(1).build(); }
    @Bean Style ratholeProtocol() { return Styles.string().oneOf("tcp", "udp").build(); }
    @Bean Style ratholeEndpoint() { return Styles.string().oneOf("servers", "clients").build(); }
    @Bean Style ratholeDecision() { return Styles.string().oneOf("APPROVE", "REJECT", "REVOKE").build(); }
    @Bean Style ratholeDeploymentToken() {
        return Styles.string().matches(Pattern.compile("[sc]_[0-9a-f]{64}"), "a deployment token").build();
    }
    @Bean Style ratholeManagementPassword() {
        return Styles.string().nonBlank().minLength(12).maxLength(200)
                .matches(Pattern.compile("[^\\p{Cc}\\p{Cs}]+"), "text without control characters").build();
    }
    @Bean Style ratholePairingCode() {
        return Styles.string().matches(Pattern.compile("[0-9]{8}"), "an eight-digit pairing code").build();
    }
    @Bean Style ratholeForwardHost() { return Styles.string().nonBlank().maxLength(64).build(); }
    @Bean Style ratholePort() { return Styles.integer().range(1, 65535).build(); }
}
