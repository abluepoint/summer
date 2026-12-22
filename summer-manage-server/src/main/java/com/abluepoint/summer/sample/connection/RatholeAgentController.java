package com.abluepoint.summer.sample.connection;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.validate.FieldValues;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RatholeAgentController {
    static final String CONFIG = "/rathole-agent/v1/config";
    static final String PAIRING = "/api/v1/public/rathole-pairing";
    private final RatholeConnections connections;

    RatholeAgentController(RatholeConnections connections) {
        this.connections = connections;
    }

    @PostMapping(PAIRING + "/{id}")
    @Field(param = "id", style = "ratholeId")
    @Field(param = "name", style = "ratholeName")
    @Field(param = "remoteUrl", style = "ratholeUrl")
    @Field(param = "purpose", required = false, nullable = true, style = "ratholePurpose")
    @Field(param = "protocol", required = false, style = "ratholeProtocol")
    @Field(param = "action", required = false, style = "ratholePeerAction")
    @Field(param = "includeRules", required = false, style = "ratholeEnabled")
    ResponseEntity<RatholeConnections.PeerStatus> pair(FieldValues fields,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        var result = connections.acceptPeer(fields.get("id", String.class), fields.get("remoteUrl", String.class),
                fields.get("name", String.class), fields.get("purpose", String.class),
                fields.get("action", String.class), authorization, Boolean.TRUE.equals(fields.get("includeRules", Boolean.class)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    @PostMapping(CONFIG)
    ResponseEntity<RatholeConnections.AgentConfig> poll(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(connections.poll(authorization));
    }
}

@Configuration(proxyBeanMethods = false)
class RatholeAgentSecurity {
    @Bean
    @Order(1)
    SecurityFilterChain ratholeAgentSecurityFilterChain(HttpSecurity http) throws Exception {
        // This protocol uses opaque deployment credentials checked by the endpoint, with no browser session.
        return http.securityMatcher(RatholeAgentController.CONFIG, RatholeAgentController.PAIRING + "/{id}")
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.POST, RatholeAgentController.CONFIG,
                                RatholeAgentController.PAIRING + "/{id}").permitAll()
                        .anyRequest().denyAll())
                .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .build();
    }
}
