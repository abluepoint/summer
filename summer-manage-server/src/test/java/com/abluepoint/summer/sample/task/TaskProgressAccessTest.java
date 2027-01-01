package com.abluepoint.summer.sample.task;

import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class TaskProgressAccessTest {
    @Test
    void missingOrExpiredTokenLifetimeFailsBeforeReadingPersistedGrants() {
        var business = mock(BusinessResourceAccess.class);
        var access = new TaskProgressAccess(business);
        for (Instant expiry : new Instant[] { null, Instant.now().minusSeconds(60) }) {
            var token = Jwt.withTokenValue("test").header("alg", "none").subject("reader")
                    .issuedAt(Instant.now().minusSeconds(3600));
            if (expiry != null) token.expiresAt(expiry);
            var authentication = new JwtAuthenticationToken(token.build(), List.of(new SimpleGrantedAuthority("SCOPE_platform.tasks.read")));
            assertThatThrownBy(() -> access.requireReadable(authentication)).isInstanceOf(AccessDeniedException.class);
        }
        verifyNoInteractions(business);
    }

    @Test
    void currentPersistentDenyStopsAStillValidToken() {
        var business = mock(BusinessResourceAccess.class);
        var access = new TaskProgressAccess(business);
        var token = Jwt.withTokenValue("test").header("alg", "none").subject("reader")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build();
        var authentication = new JwtAuthenticationToken(token, List.of(new SimpleGrantedAuthority("SCOPE_platform.tasks.read")));
        assertThatThrownBy(() -> access.requireReadable(authentication)).isInstanceOf(AccessDeniedException.class);
        verify(business).requireHttp(Domain.platform(), authentication, "GET",
                "/api/v1/platform/tasks/{taskId}/events", "platform.tasks.read");
    }
}
