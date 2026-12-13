package com.abluepoint.summer.sample.identity;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import com.abluepoint.summer.security.autoconfigure.storage.SummerSessionStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import java.util.function.Predicate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@Configuration
@EnableConfigurationProperties(SessionIndexProperties.class)
@org.springframework.context.annotation.Import({SharedHttpSessionConfiguration.class, SessionFailureConfiguration.class})
@ConditionalOnProperty(prefix = "summer.sample.session-index", name = "enabled", havingValue = "true")
class SessionIndexConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "summer.security.storage", name = "session", havingValue = "redis")
    SummerSessionStore redisSummerSessionStore(SessionIndexService index,
                                               ObjectProvider<LocalConsoleIdentityClaims> credentials) {
        return new RedisSummerSessionStore(index, actor -> {
            var identities = credentials.getIfAvailable();
            return identities == null || identities.credentialsCurrent(actor);
        });
    }
}

/**
 * Redis is authoritative for authentication. The servlet session identifier is
 * supplied by the servlet/Spring Session layer; local contexts never override
 * missing, expired, revoked or unavailable shared records.
 */
final class RedisSummerSessionStore extends org.springframework.security.web.context.HttpSessionSecurityContextRepository
        implements SummerSessionStore {
    private final SessionIndexService index;
    private final Predicate<Authentication> currentCredentials;

    RedisSummerSessionStore(SessionIndexService index, Predicate<Authentication> currentCredentials) {
        this.index = index;
        this.currentCredentials = currentCredentials;
    }

    @Override
    public org.springframework.security.core.context.SecurityContext loadContext(
            org.springframework.security.web.context.HttpRequestResponseHolder holder) {
        jakarta.servlet.http.HttpServletRequest request = holder.getRequest();
        jakarta.servlet.http.HttpSession session = request.getSession(false);
        if (session == null) return org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
        // Spring Session restores the complete authentication (including factor
        // timestamps and original token claims). The index may deny it, never mint it.
        org.springframework.security.core.context.SecurityContext stored = super.loadDeferredContext(request).get();
        if (stored.getAuthentication() == null) return stored;
        if (!currentCredentials.test(stored.getAuthentication()))
            return org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
        // Loading an authenticated session (including prompt=none) is not user input.
        SessionRecord shared = index.load(session.getId());
        if (!active(shared)) return org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
        // The code grant persists this principal. Never derive the binding from
        // cookies on /oauth2/token, which may be absent or belong to a different login.
        if (stored.getAuthentication() instanceof JwtAuthenticationToken login
                && "local-user".equals(login.getToken().getClaimAsString("summer_identity_source"))) {
            if (!shared.principal().equals(login.getName())) return SecurityContextHolder.createEmptyContext();
            var original = login.getToken();
            var bound = Jwt.withTokenValue(original.getTokenValue())
                    .headers(h -> h.putAll(original.getHeaders()))
                    .claims(c -> c.putAll(original.getClaims()))
                    .claim(LocalConsoleTokenConfiguration.SESSION_REF, shared.sessionRef()).build();
            var result = SecurityContextHolder.createEmptyContext();
            var principal = new JwtAuthenticationToken(bound, login.getAuthorities(), login.getName());
            principal.setDetails(login.getDetails());
            result.setAuthentication(principal);
            return result;
        }
        return stored;
    }

    @Override
    public org.springframework.security.core.context.DeferredSecurityContext loadDeferredContext(jakarta.servlet.http.HttpServletRequest request) {
        return new org.springframework.security.core.context.DeferredSecurityContext() {
            private org.springframework.security.core.context.SecurityContext value;
            @Override public org.springframework.security.core.context.SecurityContext get() {
                if (value == null) value = loadContext(new org.springframework.security.web.context.HttpRequestResponseHolder(request, null));
                return value;
            }
            @Override public boolean isGenerated() { return get().getAuthentication() == null; }
        };
    }

    @Override
    public void saveContext(org.springframework.security.core.context.SecurityContext context,
                            jakarta.servlet.http.HttpServletRequest request,
                            jakarta.servlet.http.HttpServletResponse response) {
        org.springframework.security.core.Authentication authentication = context.getAuthentication();
        boolean authenticated = authentication != null && authentication.isAuthenticated()
                && !(authentication instanceof org.springframework.security.authentication.AnonymousAuthenticationToken);
        jakarta.servlet.http.HttpSession session = request.getSession(authenticated);
        if (session == null) return;
        try {
            if (authenticated) index.ensureCurrent(request, authentication);
            else index.revokeCurrent(request, authentication);
            super.saveContext(context, request, response);
        } catch (RuntimeException failure) {
            session.removeAttribute(SPRING_SECURITY_CONTEXT_KEY);
            throw failure;
        }
    }

    @Override
    public boolean containsContext(jakarta.servlet.http.HttpServletRequest request) {
        jakarta.servlet.http.HttpSession session = request.getSession(false);
        if (session == null) return false;
        try {
            return active(index.load(session.getId()));
        } catch (SummerException failure) {
            if (failure.returnCode() == SampleTransportReturnCode.SESSION_STORE_UNAVAILABLE) return false;
            throw failure;
        }
    }

    private static boolean active(SessionRecord record) {
        return record != null && "ACTIVE".equals(record.status()) && record.expiresAt() != null
                && record.expiresAt().isAfter(java.time.Instant.now());
    }

}
