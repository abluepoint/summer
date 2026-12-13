package com.abluepoint.summer.sample.identity;

import com.abluepoint.summer.security.autoconfigure.storage.SummerSessionStore;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.core.context.DeferredSecurityContext;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.context.HttpRequestResponseHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;

/** Validates the credential stored in the servlet session, independently of bearer requests. */
final class LocalCredentialSessionStore extends HttpSessionSecurityContextRepository implements SummerSessionStore {
    private final LocalConsoleIdentityClaims identities;

    LocalCredentialSessionStore(LocalConsoleIdentityClaims identities) {
        this.identities = identities;
    }

    @Override
    public SecurityContext loadContext(HttpRequestResponseHolder holder) {
        return current(super.loadContext(holder));
    }

    @Override
    public DeferredSecurityContext loadDeferredContext(HttpServletRequest request) {
        var stored = super.loadDeferredContext(request);
        return new DeferredSecurityContext() {
            private SecurityContext value;

            @Override public SecurityContext get() {
                if (value == null) value = current(stored.get());
                return value;
            }

            @Override public boolean isGenerated() {
                return get().getAuthentication() == null;
            }
        };
    }

    @Override
    public void saveContext(SecurityContext context, HttpServletRequest request, HttpServletResponse response) {
        super.saveContext(context, request, response);
        // The in-memory servlet container does not use Spring Session's cookie serializer.
        if (RememberedLogin.deadline(request) == null || !(context.getAuthentication() instanceof JwtAuthenticationToken))
            return;
        var config = request.getServletContext().getSessionCookieConfig();
        String name = config.getName() != null ? config.getName() : "JSESSIONID";
        String path = config.getPath() != null ? config.getPath() : request.getContextPath();
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(name, request.getSession().getId())
                .path(path.isEmpty() ? "/" : path).domain(config.getDomain()).httpOnly(true)
                .secure(config.isSecure() || request.isSecure()).sameSite("Lax")
                .maxAge(RememberedLogin.SECONDS).build().toString());
    }

    private SecurityContext current(SecurityContext context) {
        if (context.getAuthentication() instanceof JwtAuthenticationToken login
                && login.getToken().hasClaim(RememberedLogin.UNTIL)
                && !login.getToken().getExpiresAt().isAfter(Instant.now()))
            return SecurityContextHolder.createEmptyContext();
        return identities.credentialsCurrent(context.getAuthentication())
                ? context : SecurityContextHolder.createEmptyContext();
    }
}
