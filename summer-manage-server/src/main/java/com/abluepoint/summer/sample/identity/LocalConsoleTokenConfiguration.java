package com.abluepoint.summer.sample.identity;

import com.abluepoint.summer.sample.authorization.ApplicationConnectionAccess;
import com.abluepoint.summer.sample.authorization.DesktopOAuth;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import java.time.Instant;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import java.util.*;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.AuthorizationGrantType;

@Configuration(proxyBeanMethods = false)
class LocalConsoleTokenConfiguration {
    static final String SESSION_REF = "summer_session_ref";
    private final boolean shared;
    private final ObjectProvider<SessionIndexService> sessions;

    LocalConsoleTokenConfiguration(@Value("${summer.security.storage.session:memory}") String storage,
                                   ObjectProvider<SessionIndexService> sessions) {
        this.shared = "redis".equalsIgnoreCase(storage);
        this.sessions = sessions;
    }

    private static final List<String> BUSINESS_CLAIMS = List.of("enterprise_memberships", "enterprise_capabilities",
            "platform_capabilities", "organization_id", "active_tenant_id", "active_enterprise_id", "organization_context",
            "release_operator", "summer_identity_source", "summer_managed_grants", "principal_type",
            LocalConsoleIdentityClaims.CREDENTIAL_REVISION);

    @Bean OAuth2TokenCustomizer<JwtEncodingContext> localConsoleTokenCustomizer(LocalConsoleIdentityClaims identities) {
        return context -> {
            if (context.getTokenType() == null) return;
            if ("id_token".equals(context.getTokenType().getValue())) {
                context.getClaims().claim("preferred_username", context.getPrincipal().getName())
                        .claim("name", context.getPrincipal().getName()).expiresAt(Instant.now().plusSeconds(900));
                if ("summer-ui".equals(context.getRegisteredClient().getClientId())
                        && context.getPrincipal() instanceof JwtAuthenticationToken login
                        && login.getToken().getClaim(RememberedLogin.UNTIL) instanceof String until)
                    context.getClaims().claim(RememberedLogin.UNTIL, until);
            }
            if (!"access_token".equals(context.getTokenType().getValue())) return;
            var client = context.getRegisteredClient();
            String accessType = client.getClientSettings().getSetting(ApplicationConnectionAccess.TYPE_SETTING);
            if ((ApplicationConnectionAccess.SERVICE.equals(accessType) || ApplicationConnectionAccess.MANAGED.equals(accessType))
                    && AuthorizationGrantType.CLIENT_CREDENTIALS.equals(context.getAuthorizationGrantType())) {
                context.getClaims().subject("application:" + client.getId())
                        .claim(ApplicationConnectionAccess.SERVICE_CLIENT_CLAIM, client.getId());
                return;
            }
            boolean desktop = DesktopOAuth.CLIENT_ID.equals(client.getClientId());
            if (desktop) {
                if (!(context.getPrincipal() instanceof JwtAuthenticationToken user)
                        || !"local-user".equals(user.getToken().getClaimAsString("summer_identity_source"))
                        || context.getAuthorization() == null)
                    throw new OAuth2AuthenticationException("invalid_grant");
                context.getClaims().claim(DesktopOAuth.GRANT, context.getAuthorization().getId());
            }
            boolean rememberDesktop = shared && desktop && DesktopOAuth.remembersLogin(context.getAuthorization());
            boolean startDesktop = rememberDesktop && AuthorizationGrantType.AUTHORIZATION_CODE.equals(context.getAuthorizationGrantType());
            if (shared && (desktop || "summer-ui".equals(client.getClientId()))
                    && !AuthorizationGrantType.CLIENT_CREDENTIALS.equals(context.getAuthorizationGrantType())) {
                if (!(context.getPrincipal() instanceof JwtAuthenticationToken principal))
                    throw new OAuth2AuthenticationException("invalid_grant");
                // Check the signed-in browser once at redemption. Rotation must
                // validate the same desktop record, never recreate or extend it.
                String ref = rememberDesktop && !startDesktop
                        ? SessionIndexService.desktopReference(context.getAuthorization().getId())
                        : principal.getToken().getClaimAsString(SESSION_REF);
                if (!sessions.getObject().activeFor(ref, principal.getName()))
                    throw new OAuth2AuthenticationException("invalid_grant");
                if (!startDesktop) context.getClaims().claim(SESSION_REF, ref);
            }
            if (!(desktop || "summer-ui".equals(client.getClientId()) || ApplicationConnectionAccess.LOGIN.equals(accessType)
                    || ApplicationConnectionAccess.MANAGED.equals(accessType))
                    || !(context.getPrincipal() instanceof JwtAuthenticationToken login)
                    || !"local-user".equals(login.getToken().getClaimAsString("summer_identity_source"))) return;
            if (!identities.credentialsCurrent(login))
                throw new OAuth2AuthenticationException("invalid_grant");
            var claims = identities.resolve(login.getName(), login.getToken().getClaims());
            if ("summer-ui".equals(client.getClientId()) && claims.containsKey("customer_tenants"))
                context.getClaims().claim("customer_tenants", claims.get("customer_tenants"));
            for (String key : BUSINESS_CLAIMS) if (claims.containsKey(key)) context.getClaims().claim(key, claims.get(key));
            if (startDesktop) {
                String ref = sessions.getObject().rememberDesktop(context.getAuthorization().getId(),
                        login.getToken().getClaimAsString(SESSION_REF), login.getName(),
                        client.getTokenSettings().getRefreshTokenTimeToLive());
                if (ref == null) throw new OAuth2AuthenticationException("invalid_grant");
                context.getClaims().claim(SESSION_REF, ref);
            }
            // OAuth scope remains the client's authorized scopes; grants are read from current resources.
        };
    }

    @Bean JwtAuthenticationConverter localConsoleJwtAuthenticationConverter(LocalConsoleIdentityClaims identities,
            ObjectProvider<OAuth2AuthorizationService> grants) {
        var converter = new JwtAuthenticationConverter();
        var authorities = new JwtGrantedAuthoritiesConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            // Reject pre-upgrade console JWTs too. Other clients never need a login cookie.
            boolean console = jwt.hasClaim(SESSION_REF) || (jwt.getAudience() != null
                    && jwt.getAudience().contains("summer-ui")
                    && !jwt.hasClaim(ApplicationConnectionAccess.SERVICE_CLIENT_CLAIM));
            if (shared && console && !sessions.getObject().activeFor(jwt.getClaimAsString(SESSION_REF), jwt.getSubject()))
                throw new InvalidBearerTokenException("Console session expired or revoked");
            if (!identities.credentialsCurrent(jwt)) throw new InvalidBearerTokenException("Login credentials have changed");
            if (jwt.getAudience() != null && jwt.getAudience().contains(DesktopOAuth.CLIENT_ID)) {
                String id = jwt.getClaimAsString(DesktopOAuth.GRANT);
                var active = id == null ? null : grants.getObject().findById(id);
                if (active == null || !active.getPrincipalName().equals(jwt.getSubject())
                        || active.getAccessToken() == null || !active.getAccessToken().isActive()
                        || !active.getAccessToken().getToken().getTokenValue().equals(jwt.getTokenValue()))
                    throw new InvalidBearerTokenException("Desktop authorization expired or revoked");
            }
            return authorities.convert(jwt);
        });
        return converter;
    }
}
