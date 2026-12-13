package com.abluepoint.summer.sample.identity;

import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.authority.FactorGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.slf4j.LoggerFactory;
import com.abluepoint.summer.security.autoconfigure.SummerSecurityProperties;
import com.abluepoint.summer.security.autoconfigure.storage.SummerSessionStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Development-only bridge: turns the sample's local form login into the same
 * claim shape used by the bearer-token API. Production deployments must use a
 * real OIDC issuer and must not rely on this in-memory identity.
 */
@Configuration
@AutoConfigureBefore(com.abluepoint.summer.security.autoconfigure.SummerSecurityAutoConfiguration.class)
class LocalConsoleAuthenticationConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "summer.security.storage", name = "session", havingValue = "memory", matchIfMissing = true)
    SummerSessionStore localCredentialSessionStore(LocalConsoleIdentityClaims identities) {
        return new LocalCredentialSessionStore(identities);
    }

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    AuthenticationSuccessHandler localConsoleAuthenticationSuccessHandler(
            SummerSecurityProperties properties,
            SecurityContextRepository securityContextRepository,
            LocalConsoleIdentityClaims identityClaims,
            LoginLogs loginLogs,
            PersonalDevices devices,
            SystemMessages messages
    ) {
        SavedRequestAwareAuthenticationSuccessHandler savedRequestHandler =
                new SavedRequestAwareAuthenticationSuccessHandler();
        savedRequestHandler.setDefaultTargetUrl(defaultWorkspaceUrl(
                properties.getAuthorizationServer().getLoginPage()));
        return (request, response, authentication) -> {
            if (!(authentication instanceof UsernamePasswordAuthenticationToken)) {
                savedRequestHandler.onAuthenticationSuccess(request, response, authentication);
                return;
            }
            Instant now = Instant.now();
            String revision = authentication.getPrincipal() instanceof AuthUserService.LocalLoginUser user
                    ? user.credentialRevision() : null;
            var credential = revision == null ? Map.<String, Object>of()
                    : Map.<String, Object>of(LocalConsoleIdentityClaims.CREDENTIAL_REVISION, revision);
            Map<String, Object> resolvedClaims = identityClaims.resolve(authentication.getName(), credential);
            Instant rememberUntil = RememberedLogin.deadline(request);
            Jwt jwt = Jwt.withTokenValue("local-console-session")
                    .header("alg", "none")
                    .subject(authentication.getName())
                    .claim("name", authentication.getName())
                    .claim("principal_type", "USER")
                    .claims(values -> {
                        values.putAll(resolvedClaims);
                        // Keep custom claims scalar without adding types to the JDBC security mapper.
                        if (rememberUntil != null) values.put(RememberedLogin.UNTIL, rememberUntil.toString());
                    })
                    .issuedAt(now)
                    .expiresAt(rememberUntil != null ? rememberUntil : now.plusSeconds(8 * 60 * 60))
                    .build();

            List<GrantedAuthority> authorities = new ArrayList<>();
            LocalConsoleIdentityClaims.capabilities(resolvedClaims).forEach(value -> authorities.add(new SimpleGrantedAuthority("SCOPE_" + value)));
            // Session callers have the console's declared delegation surface. Current resource
            // permissions remain the business grant; old capability claims cannot create one.
            properties.getAuthorizationServer().getClients().stream()
                    .filter(client -> "summer-ui".equals(client.getId()))
                    .flatMap(client -> client.getScopes().stream())
                    .forEach(scope -> authorities.add(new SimpleGrantedAuthority("SCOPE_" + scope)));
            authorities.add(FactorGrantedAuthority.fromFactor("PASSWORD"));
            JwtAuthenticationToken localJwt = new JwtAuthenticationToken(jwt, authorities, authentication.getName());
            SecurityContext context = SecurityContextHolder.getContext();
            context.setAuthentication(localJwt);
            securityContextRepository.saveContext(context, request, response);
            loginLogs.record(request, authentication.getName(), LoginLog.Result.SUCCESS);
            try {
                devices.register(authentication.getName(), request, response);
            } catch (DataAccessException failure) {
                LoggerFactory.getLogger(LocalConsoleAuthenticationConfiguration.class)
                        .warn("Unable to write personal device record ({})", failure.getClass().getSimpleName());
            }
            try {
                messages.deliver(authentication.getName(), "账号登录提醒", "您的账号已成功登录。如非本人操作，请及时修改密码并检查登录会话。");
            } catch (DataAccessException failure) {
                LoggerFactory.getLogger(LocalConsoleAuthenticationConfiguration.class)
                        .warn("Unable to deliver login notification ({})", failure.getClass().getSimpleName());
            }
            savedRequestHandler.onAuthenticationSuccess(request, response, localJwt);
        };
    }

    private static String defaultWorkspaceUrl(String loginPage) {
        if (loginPage == null || loginPage.isBlank()) {
            return "/dashboard/workplace";
        }
        try {
            URI uri = URI.create(loginPage);
            if (uri.isAbsolute()) {
                return uri.resolve("/dashboard/workplace").toString();
            }
        } catch (IllegalArgumentException ignored) {
            // Fall back to the local path when the configured login page is invalid.
        }
        return "/dashboard/workplace";
    }
}
