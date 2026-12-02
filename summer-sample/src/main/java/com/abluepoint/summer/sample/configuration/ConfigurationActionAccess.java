package com.abluepoint.summer.sample.configuration;

import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.springframework.stereotype.Component;
import org.springframework.security.core.Authentication;
import org.springframework.security.access.AccessDeniedException;

@Component
public class ConfigurationActionAccess {
    private final com.abluepoint.summer.sample.resource.BusinessResourceAccess business;
    ConfigurationActionAccess(com.abluepoint.summer.sample.resource.BusinessResourceAccess business) {
        this.business = business;
    }
    private void requireDictionary(Authentication actor, String... scopes) {
        if (!business.require(Domain.platform(), actor, scopes))
            throw new AccessDeniedException("Platform dictionary permission required");
    }
    public void requirePublicDictionary(Authentication actor) {
        requireDictionary(actor, "platform.dictionary.read");
    }
    public void requirePublishedDictionary(Authentication actor) {
        if (!business.requireHttp(Domain.platform(),
                actor, "GET", "/public/dictionaries/{code}", "platform.dictionary.read"))
            throw new AccessDeniedException("Platform dictionary permission required");
    }

    /** Plugin reads use the same authenticated parameter detail resource. */
    public void requirePublishedParameter(Authentication auth) {
        if (auth == null || !auth.isAuthenticated()
                || auth instanceof org.springframework.security.authentication.AnonymousAuthenticationToken
                || !business.requireHttp(
                Domain.platform(),
                auth, "GET", "/api/v1/platform/system-parameters/{key}",
                "system.parameter.read", "platform.parameter.read", "customer.read"))
            throw new AccessDeniedException("Configuration read denied");
    }
    public void require(String resource,String action,Authentication auth) {
        String prefix="dictionaries".equals(resource)?"platform.dictionary":"system.parameter";
        String permission=prefix+"."+action;
        var delegated = "read".equals(action)
                ? ("system-parameters".equals(resource) ? new String[]{permission, "platform.parameter.read", "customer.read"} : new String[]{permission})
                : ("system-parameters".equals(resource)
                    ? new String[]{permission, prefix+".write", "platform.parameter."+action, "platform.parameter.write"}
                    : new String[]{permission, prefix+".write"});
        if ("dictionaries".equals(resource)) { requireDictionary(auth, delegated); return; }
        if (!business.require(Domain.platform(), auth, delegated))
            throw new AccessDeniedException("Platform system parameter permission required");
    }
}
