package com.abluepoint.summer.sample.identity;

import com.abluepoint.summer.security.autoconfigure.storage.SummerSessionStore;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.context.DeferredSecurityContext;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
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

    private SecurityContext current(SecurityContext context) {
        return identities.credentialsCurrent(context.getAuthentication())
                ? context : SecurityContextHolder.createEmptyContext();
    }
}
