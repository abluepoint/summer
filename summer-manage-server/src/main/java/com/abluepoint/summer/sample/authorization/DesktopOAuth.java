package com.abluepoint.summer.sample.authorization;

import com.abluepoint.summer.security.autoconfigure.SummerAuthorizationServerExtension;
import jakarta.servlet.http.HttpServletRequest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.server.authorization.*;
import org.springframework.security.oauth2.server.authorization.authentication.*;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The desktop registration is independent of the browser and managed applications. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "summer.security.storage", name = {"oauth-client", "authorization"}, havingValue = "jdbc")
@ConditionalOnProperty(prefix = "summer.security.authorization-server", name = "enabled", havingValue = "true")
public class DesktopOAuth {
    public static final String CLIENT_ID = "summer-desktop";
    public static final String SETUP = "summer.connections.setup";
    public static final String GRANT = "summer_desktop_grant";
    public record GrantRemoved(String id, String username) {}

    // Only the original authorization request can opt in. Refresh and
    // revocation requests cannot upgrade an existing browser-bound grant.
    public static boolean remembersLogin(OAuth2Authorization authorization) {
        OAuth2AuthorizationRequest request = authorization.getAttribute(OAuth2AuthorizationRequest.class.getName());
        return request != null && CLIENT_ID.equals(request.getClientId())
                && "true".equals(request.getAdditionalParameters().get("summer_remember_login"));
    }

    private static final String ID = "summer-desktop-v1";
    private static final String USED = "summer_used_refresh_hashes";
    private static final Pattern REFRESH = Pattern.compile("([0-9a-f-]{36})\\.[A-Za-z0-9_-]{43}");
    private static final SecureRandom RANDOM = new SecureRandom();

    static RegisteredClient registration() {
        return RegisteredClient.withId(ID).clientId(CLIENT_ID).clientName("Summer Client")
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUri("http://127.0.0.1/oauth2/callback")
                .scope("enterprise.agent-execution.run")
                .scope("platform.capabilities.read").scope("platform.capabilities.write")
                .clientSettings(ClientSettings.builder().requireProofKey(true).requireAuthorizationConsent(true).build())
                .tokenSettings(TokenSettings.builder().authorizationCodeTimeToLive(Duration.ofMinutes(2))
                        .accessTokenTimeToLive(Duration.ofMinutes(15)).refreshTokenTimeToLive(Duration.ofDays(7))
                        .reuseRefreshTokens(false).build()).build();
    }

    @Bean
    @ConditionalOnProperty(name = "spring.flyway.enabled", havingValue = "true", matchIfMissing = true)
    ApplicationRunner registerDesktop(JdbcSummerOAuthClientStore clients) {
        return args -> {
            if (!clients.isRegistered(CLIENT_ID)) {
                if (clients.findById(ID) != null)
                    throw new IllegalStateException("Reserved desktop registration ID already in use");
                try {
                    clients.save(registration());
                } catch (org.springframework.dao.DuplicateKeyException | IllegalArgumentException concurrent) {
                    if (!clients.isRegistered(CLIENT_ID)) throw concurrent;
                }
            }
            var installed = clients.findByClientId(CLIENT_ID);
            if (installed != null && !matches(installed))
                throw new IllegalStateException("Existing summer-desktop registration does not match the built-in policy");
        };
    }

    // Keep the stored registration and all existing consents intact. Only the
    // exact built-in PKCE client can request these additional scopes at login.
    static RegisteredClient forAuthorization(RegisteredClient client) {
        if (client == null || !CLIENT_ID.equals(client.getClientId())
                || !client.getScopes().equals(registration().getScopes()) || !matches(client)) return client;
        return withSetup(client);
    }

    private static RegisteredClient withSetup(RegisteredClient client) {
        return RegisteredClient.from(client).scope(SETUP).scope("enterprise.agent-runtimes.write").build();
    }

    private static boolean matches(RegisteredClient client) {
        var expected = registration();
        return ID.equals(client.getId()) && CLIENT_ID.equals(client.getClientId()) && client.getClientSecret() == null
                && client.getRedirectUris().equals(expected.getRedirectUris())
                && client.getClientAuthenticationMethods().equals(expected.getClientAuthenticationMethods())
                && client.getAuthorizationGrantTypes().equals(expected.getAuthorizationGrantTypes())
                && (client.getScopes().equals(expected.getScopes()) || client.getScopes().equals(withSetup(expected).getScopes()))
                && client.getClientSettings().isRequireProofKey()
                && client.getClientSettings().isRequireAuthorizationConsent()
                && client.getTokenSettings().getAccessTokenTimeToLive().equals(expected.getTokenSettings().getAccessTokenTimeToLive())
                && client.getTokenSettings().getAuthorizationCodeTimeToLive().equals(expected.getTokenSettings().getAuthorizationCodeTimeToLive())
                && client.getTokenSettings().getRefreshTokenTimeToLive().equals(expected.getTokenSettings().getRefreshTokenTimeToLive())
                && !client.getTokenSettings().isReuseRefreshTokens();
    }

    @Bean
    SummerAuthorizationServerExtension desktopAuthorization(JdbcSummerOAuthClientStore clients,
            OAuth2AuthorizationService store, JdbcOperations db, PlatformTransactionManager transactions,
            ApplicationEventPublisher events) {
        var tx = new TransactionTemplate(transactions);
        return server -> {
            // Code redemption still uses Spring's public client PKCE authentication.
            server.clientAuthentication(auth -> auth.authenticationConverter(DesktopOAuth::publicRequest)
                    .authenticationProvider(new AuthenticationProvider() {
                        @Override public boolean supports(Class<?> type) { return type == PublicRequest.class; }
                        @Override public Authentication authenticate(Authentication request) {
                            var client = clients.findByClientId(CLIENT_ID);
                            if (client == null || !matches(client)) throw new OAuth2AuthenticationException("invalid_client");
                            return new OAuth2ClientAuthenticationToken(client, ClientAuthenticationMethod.NONE, null);
                        }
                    }));
            server.tokenEndpoint(endpoint -> endpoint.authenticationProviders(providers ->
                    providers.replaceAll(provider -> provider instanceof OAuth2AuthorizationCodeAuthenticationProvider
                            || provider instanceof OAuth2RefreshTokenAuthenticationProvider
                            ? new Rotation(provider, store, db, tx, events) : provider)));
            server.tokenRevocationEndpoint(endpoint -> endpoint.authenticationProviders(providers ->
                    providers.replaceAll(provider -> provider instanceof OAuth2TokenRevocationAuthenticationProvider
                            ? new Rotation(provider, store, db, tx, events) : provider)));
        };
    }

    private static final class PublicRequest extends OAuth2ClientAuthenticationToken {
        PublicRequest() { super(CLIENT_ID, ClientAuthenticationMethod.NONE, null, Map.of()); }
    }

    private static Authentication publicRequest(HttpServletRequest request) {
        if (!CLIENT_ID.equals(request.getParameter("client_id")) || !"POST".equals(request.getMethod())) return null;
        String path = request.getRequestURI().substring(request.getContextPath().length());
        boolean revoke = "/oauth2/revoke".equals(path);
        if (!revoke && !("/oauth2/token".equals(path) && "refresh_token".equals(request.getParameter("grant_type"))))
            return null;
        var allowed = revoke ? Set.of("client_id", "token", "token_type_hint")
                : Set.of("client_id", "grant_type", "refresh_token");
        if (request.getHeader("Authorization") != null || request.getQueryString() != null
                || !allowed.containsAll(request.getParameterMap().keySet())
                || request.getParameterMap().values().stream().anyMatch(values -> values.length != 1))
            throw new OAuth2AuthenticationException("invalid_request");
        return new PublicRequest();
    }

    /** Lock one authorization across redemption, token rotation and revocation, including across JVMs. */
    private record Rotation(AuthenticationProvider delegate, OAuth2AuthorizationService store,
                            JdbcOperations db, TransactionTemplate tx, ApplicationEventPublisher events) implements AuthenticationProvider {
        @Override public boolean supports(Class<?> type) { return delegate.supports(type); }

        @Override public Authentication authenticate(Authentication request) {
            if (!(request.getPrincipal() instanceof OAuth2ClientAuthenticationToken client)
                    || !CLIENT_ID.equals(client.getPrincipal())) return delegate.authenticate(request);
            if (!client.isAuthenticated() || client.getRegisteredClient() == null || !matches(client.getRegisteredClient()))
                throw new OAuth2AuthenticationException("invalid_client");
            var answer = tx.execute(status -> exchange(request, client));
            // Commit invalidation on reuse before returning invalid_grant to the caller.
            if (answer == null) throw new OAuth2AuthenticationException("invalid_grant");
            return answer;
        }

        private void remove(OAuth2Authorization grant) {
            store.remove(grant);
            if (remembersLogin(grant)) events.publishEvent(new GrantRemoved(grant.getId(), grant.getPrincipalName()));
        }

        private Authentication exchange(Authentication request, OAuth2ClientAuthenticationToken client) {
            boolean revoke = request instanceof OAuth2TokenRevocationAuthenticationToken;
            String id;
            String previous = null;
            if (request instanceof OAuth2AuthorizationCodeAuthenticationToken code) {
                var rows = db.queryForList("select id from oauth2_authorization where registered_client_id=? "
                        + "and authorization_code_value=? for update", String.class, ID, code.getCode());
                if (rows.size() != 1) return null;
                id = rows.getFirst();
            } else {
                previous = revoke ? ((OAuth2TokenRevocationAuthenticationToken) request).getToken()
                        : ((OAuth2RefreshTokenAuthenticationToken) request).getRefreshToken();
                var match = REFRESH.matcher(previous);
                if (!match.matches()) return revoke ? request : null;
                id = match.group(1);
                var rows = db.queryForList("select id from oauth2_authorization where id=? and registered_client_id=? for update",
                        String.class, id, ID);
                if (rows.isEmpty()) return revoke ? request : null;
            }
            var grant = store.findById(id);
            if (grant == null || !ID.equals(grant.getRegisteredClientId())) return revoke ? request : null;
            String used = grant.getAttribute(USED);
            if (used == null) used = "";
            if (previous != null) {
                String fingerprint = DigestUtils.sha256Hex(previous) + ",";
                if (used.contains(fingerprint)) {
                    remove(grant);
                    return revoke ? request : null;
                }
                if (grant.getRefreshToken() == null || !grant.getRefreshToken().getToken().getTokenValue().equals(previous))
                    return revoke ? request : null;
                if (revoke) {
                    remove(grant);
                    return request;
                }
                // Bound the serialized history in the existing TEXT column. Refuse
                // further rotation rather than discarding evidence of replay.
                if (used.length() >= 48_000) {
                    remove(grant);
                    return null;
                }
                used += fingerprint;
            } else if (grant.getToken(OAuth2AuthorizationCode.class) == null
                    || !grant.getToken(OAuth2AuthorizationCode.class).isActive()) {
                remove(grant);
                return null;
            }
            var issued = (OAuth2AccessTokenAuthenticationToken) delegate.authenticate(request);
            // Spring intentionally omits the first refresh token for public PKCE clients.
            // Only this registered native client receives a rotating, bounded token family.
            byte[] random = new byte[32];
            RANDOM.nextBytes(random);
            Instant now = Instant.now();
            Instant deadline = previous == null ? now.plus(client.getRegisteredClient().getTokenSettings().getRefreshTokenTimeToLive())
                    : grant.getRefreshToken().getToken().getExpiresAt();
            var next = new OAuth2RefreshToken(id + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(random),
                    now, deadline);
            var updated = store.findById(id);
            store.save(OAuth2Authorization.from(updated).attribute(USED, used).refreshToken(next).build());
            return new OAuth2AccessTokenAuthenticationToken(client.getRegisteredClient(), client, issued.getAccessToken(),
                    next, issued.getAdditionalParameters());
        }
    }
}
