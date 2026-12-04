package com.abluepoint.summer.sample.connection;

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
    private final RatholeConnections connections;

    RatholeAgentController(RatholeConnections connections) {
        this.connections = connections;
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
        return http.securityMatcher(RatholeAgentController.CONFIG)
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.POST, RatholeAgentController.CONFIG).permitAll()
                        .anyRequest().denyAll())
                .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .build();
    }
}
