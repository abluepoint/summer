package com.abluepoint.summer.sample.task;

import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import java.time.Instant;

/** Rechecks the live persisted decision before delivering another event batch. */
@Component
class TaskProgressAccess {
    private final BusinessResourceAccess business;

    TaskProgressAccess(BusinessResourceAccess business) {
        this.business = business;
    }

    void requireReadable(Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken jwt)
                || jwt.getToken().getExpiresAt() == null || !jwt.getToken().getExpiresAt().isAfter(Instant.now())) {
            throw new AccessDeniedException("Task progress access expired");
        }
        if (!business.requireHttp(Domain.platform(), authentication, "GET",
                "/api/v1/platform/tasks/{taskId}/events", "platform.tasks.read")) {
            throw new AccessDeniedException("Task progress access revoked");
        }
    }
}
