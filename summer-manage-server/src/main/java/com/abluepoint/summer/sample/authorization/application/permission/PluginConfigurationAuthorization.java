package com.abluepoint.summer.sample.authorization.application.permission;

import com.abluepoint.summer.sample.authorization.AuthorizationDomainVersions;
import com.abluepoint.summer.sample.authorization.EnterpriseRequestContext;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.PluginHandlerMapping;
import com.abluepoint.summer.sample.resource.PluginConfigurationGate;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import java.util.function.Supplier;

/** A tenant plugin read must satisfy both its own current operation and the source's ordinary interface and DATA grant. */
@Service
public final class PluginConfigurationAuthorization implements PluginConfigurationGate {
    private record Read(Authentication actor, String resource, String interfaceId) {}
    private static final ThreadLocal<Read> CURRENT = new ThreadLocal<>();
    private final ManagedPermissionAccess membership;
    private final BusinessResourceAuthorization business;
    private final AuthorizationDomainVersions versions;

    PluginConfigurationAuthorization(ManagedPermissionAccess membership, BusinessResourceAuthorization business,
                                     AuthorizationDomainVersions versions) {
        this.membership = membership;
        this.business = business;
        this.versions = versions;
    }

    public static String source(Domain domain, Authentication actor, String resource, String action) {
        Read read = CURRENT.get();
        if (read == null) return null;
        if (!domain.equals(Domain.platform()) || actor != read.actor() || !resource.equals(read.resource())
                || !"read".equals(action)) throw denied();
        return read.interfaceId();
    }

    @Override public <T> T read(String tenantId, Authentication actor, Source source, Supplier<T> query) {
        var caller = tenantId == null ? Domain.platform() : Domain.tenant(tenantId);
        if (CURRENT.get() != null || actor == null || actor != SecurityContextHolder.getContext().getAuthentication()
                || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes context)
                || !caller.equals(context.getRequest().getAttribute(ManagedConsumerAccess.DOMAIN_ATTRIBUTE))
                || !(context.getRequest().getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE) instanceof HandlerMethod handler)
                || handler.getBeanType() != PluginHandlerMapping.class || !membership.active(caller,actor)) throw denied();
        // An explicit restriction in the caller's token is an additional upper bound. Public PKCE clients
        // may carry no membership hints, in which case only the current managed membership is authoritative.
        if (tenantId != null && actor instanceof JwtAuthenticationToken jwt
                && (jwt.getToken().hasClaim("enterprise_memberships") || jwt.getToken().hasClaim("customer_tenants")))
            EnterpriseRequestContext.requireMembership(tenantId,actor);

        return versions.readManaged(Domain.platform(), revision -> {
            var target = switch (source) {
                case DICTIONARY -> new Read(actor,"dictionaries",business.authorizedHttp(Domain.platform(),actor,"GET",
                        "/public/dictionaries/{code}","platform.dictionary.read").id());
                case PARAMETER -> new Read(actor,"system-parameters",business.authorizedHttp(Domain.platform(),actor,"GET",
                        "/api/v1/platform/system-parameters/{key}","system.parameter.read","platform.parameter.read","customer.read").id());
            };
            CURRENT.set(target);
            try {
                T value = query.get();
                if (actor != SecurityContextHolder.getContext().getAuthentication() || !membership.active(caller,actor))
                    throw denied();
                return value;
            } finally {
                CURRENT.remove();
            }
        });
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Current plugin caller required for configuration read");
    }
}
