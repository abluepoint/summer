package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.sample.authorization.application.permission.ManagedConsumerAccess;
import com.abluepoint.summer.sample.development.ProjectFiles;
import com.abluepoint.summer.sample.development.RemoteCodexChannel;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeFileRequestsTest {
    private final RuntimeConnectionService.FileRuntime runtime =
            new RuntimeConnectionService.FileRuntime("runtime", "tenant", "credential");

    @Test void executionScopeUsesDirectBridgeWithoutManagementOrStandaloneGrants() throws IOException {
        var access = mock(ManagedConsumerAccess.class);
        var runtimeAccess = mock(RuntimeAccess.class);
        var channel = mock(RemoteCodexChannel.class);
        var legacy = mock(RuntimeFileRequests.class);
        var cloud = mock(CloudProjectFiles.class);
        var grants = mock(ProjectFileGrants.class);
        var files = new ConnectedProjectFilesConfiguration().connectedProjectFiles(
                legacy, access, cloud, grants, runtimeAccess, channel);
        var ref = new ProjectFiles.ProjectRef("tenant", UUID.randomUUID(), UUID.randomUUID(), null,
                new ProjectFiles.Workspace("/work/demo", false, null));
        var actor = new JwtAuthenticationToken(Jwt.withTokenValue("test").header("alg", "none").subject("alice")
                .claim("scope", "enterprise.agent-execution.run").expiresAt(Instant.now().plusSeconds(60)).build(),
                List.of());
        when(access.managed(Domain.tenant("tenant"))).thenReturn(true);
        when(runtimeAccess.fileRuntime("tenant", "alice", ref.runtimeId())).thenReturn(runtime);
        when(channel.projectFiles(ref, "credential", "list", List.of(), Map.of()))
                .thenReturn(Optional.of(JsonMapper.builder().build().readTree("{\"value\":[]}")));
        assertTrue(files.list(ref, actor, List.of()).isEmpty());
        when(runtimeAccess.fileRuntime("tenant", "alice", ref.runtimeId())).thenReturn(runtime)
                .thenThrow(new AccessDeniedException("revoked"));
        assertThrows(AccessDeniedException.class, () -> files.list(ref, actor, List.of()));
        verifyNoInteractions(legacy, cloud);
    }

    @Test void bridgeWithoutFileAccessReportsItsStateAndOnlyFallsBackToAnActiveAgent() throws IOException {
        var access = mock(ManagedConsumerAccess.class);
        var runtimeAccess = mock(RuntimeAccess.class);
        var channel = mock(RemoteCodexChannel.class);
        var legacy = mock(RuntimeFileRequests.class);
        var files = new ConnectedProjectFilesConfiguration().connectedProjectFiles(
                legacy, access, mock(CloudProjectFiles.class), mock(ProjectFileGrants.class), runtimeAccess, channel);
        var ref = new ProjectFiles.ProjectRef("tenant", UUID.randomUUID(), UUID.randomUUID(), null,
                new ProjectFiles.Workspace("/work/demo", false, null));
        var actor = new JwtAuthenticationToken(Jwt.withTokenValue("test").header("alg", "none").subject("alice")
                .claim("scope", "enterprise.agent-execution.run enterprise.agent-runtimes.read")
                .expiresAt(Instant.now().plusSeconds(60)).build(), List.of());
        when(access.managed(Domain.tenant("tenant"))).thenReturn(true);
        when(runtimeAccess.fileRuntime("tenant", "alice", ref.runtimeId())).thenReturn(runtime);
        when(channel.connectionOnline("tenant", runtime.id())).thenReturn(Optional.of(true));
        var disabled = assertThrows(IOException.class, () -> files.list(ref, actor, List.of()));
        assertEquals(ProjectFiles.ReturnCode.RUNTIME_UNAVAILABLE, ProjectFiles.ReturnCode.from(disabled));
        assertTrue(disabled.getMessage().contains("提供项目文件访问"));
        when(channel.connectionOnline("tenant", runtime.id())).thenReturn(Optional.of(false));
        assertTrue(assertThrows(IOException.class, () -> files.list(ref, actor, List.of()))
                .getMessage().contains("离线"));
        verify(legacy, never()).exchange(any(), any());

        when(legacy.exchange(eq(runtime), any())).thenReturn("{\"value\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        when(channel.connectionOnline("tenant", runtime.id())).thenReturn(Optional.empty());
        assertTrue(files.list(ref, actor, List.of()).isEmpty());
        when(channel.connectionOnline("tenant", runtime.id())).thenReturn(Optional.of(true));
        when(legacy.hasPoller(runtime)).thenReturn(true);
        assertTrue(files.list(ref, actor, List.of()).isEmpty());
        verify(legacy, times(2)).exchange(eq(runtime), any());
    }

    @Test void onlyMatchingAuthenticatedPollsEnableFallbackUntilInvalidation() {
        var files = new RuntimeFileRequests(Duration.ofSeconds(2), Duration.ofSeconds(2));
        assertFalse(files.hasPoller(runtime));
        assertNull(files.claim(runtime));
        assertTrue(files.hasPoller(runtime));
        assertFalse(files.hasPoller(new RuntimeConnectionService.FileRuntime("runtime", "tenant", "rotated")));
        assertFalse(files.hasPoller(new RuntimeConnectionService.FileRuntime("runtime", "other", "credential")));
        files.invalidate(runtime.id());
        assertFalse(files.hasPoller(runtime));
    }

    @Test void offlineDoesNotLeaveARequest() {
        var files = new RuntimeFileRequests(Duration.ofMillis(20), Duration.ofSeconds(10));
        assertTrue(assertThrows(IOException.class, () -> files.exchange(runtime, new byte[0]))
                .getMessage().contains("开启项目文件访问"));
        assertNull(files.claim(runtime));
    }

    @Test void onlyOneCallerAndOneMatchingResultPerRuntime() throws Exception {
        var files = new RuntimeFileRequests(Duration.ofSeconds(2), Duration.ofSeconds(2));
        var other = new RuntimeConnectionService.FileRuntime("runtime", "tenant", "rotated");
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = pool.submit(() -> files.exchange(runtime, new byte[]{1}));
            RuntimeFileRequests.Claim claim = null;
            for (int i = 0; i < 100 && claim == null; i++) {
                Thread.sleep(5);
                assertNull(files.claim(other));
                claim = files.claim(runtime);
            }
            assertNotNull(claim);
            assertNull(files.claim(runtime));
            assertThrows(IOException.class, () -> files.exchange(runtime, new byte[0]));
            assertFalse(files.complete(other, claim.id(), new byte[0]));
            assertTrue(files.complete(runtime, claim.id(), new byte[]{2}));
            assertFalse(files.complete(runtime, claim.id(), new byte[0]));
            assertArrayEquals(new byte[]{2}, result.get(1, TimeUnit.SECONDS));
        }
    }
}
