package com.abluepoint.summer.sample.authorization;

import com.abluepoint.summer.security.authorization.ResourceAuthorization;

/** One authoritative implementation per persisted domain mode; never combines policy results. */
public interface AuthorizationPolicy {
    String mode();
    default ResourceAuthorization.Decision decide(ResourceAuthorization.Request request, long revision, Long catalogRevision) {
        return decide(request, revision);
    }
    ResourceAuthorization.Decision decide(ResourceAuthorization.Request request, long revision);
}
