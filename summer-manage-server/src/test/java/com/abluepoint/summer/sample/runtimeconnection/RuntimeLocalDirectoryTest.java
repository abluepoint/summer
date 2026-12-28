package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.mvc.validate.FieldValues;
import com.abluepoint.summer.sample.development.RemoteCodexChannel;
import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class RuntimeLocalDirectoryTest {
    @Test
    void recentConnectionOnlyChangesAfterAnAuthenticatedRatholeSubscription() throws Exception {
        String token = "a".repeat(43);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.US_ASCII)));
        var runtime = new RuntimeConnection(UUID.randomUUID().toString(), "tenant", "local",
                "CODEX_APP_SERVER", hash, Instant.now());
        var entities = mock(EntityManager.class);
        var channel = mock(RemoteCodexChannel.class);
        var service = new RuntimeConnectionService(entities, null, null, null, channel, null, mock(PlatformTransactionManager.class));
        when(entities.find(RuntimeConnection.class, runtime.id, LockModeType.PESSIMISTIC_WRITE)).thenReturn(runtime);
        when(channel.provider()).thenReturn(com.abluepoint.summer.sample.development.AgentRuntime.Provider.CODEX_APP_SERVER);
        when(channel.acceptsRathole("tenant", runtime.id)).thenReturn(true);
        String authorization = "Bearer " + token;
        var client = UUID.randomUUID();
        var subscription = new RemoteCodexChannel.Subscription(UUID.randomUUID(), 1, 0);
        when(channel.subscribe(client, null)).thenReturn(subscription).thenThrow(new IOException());

        assertThatThrownBy(() -> service.checkIn(runtime.id, authorization, "/legacy")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.subscribeCodex(runtime.id, "Bearer " + "b".repeat(43), client, null, true))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(runtime.lastConnectedAt).isNull();
        assertThat(runtime.lastSeenAt).isNull();

        assertThat(service.subscribeCodex(runtime.id, authorization, client, null, true)).isEqualTo(subscription);
        var connected = runtime.lastConnectedAt;
        assertThat(connected).isNotNull();
        assertThatThrownBy(() -> service.subscribeCodex(runtime.id, authorization, client, null, true))
                .isInstanceOf(IOException.class);
        assertThat(runtime.lastConnectedAt).isEqualTo(connected);
    }

    @Test
    @SuppressWarnings("unchecked")
    void reportsAndEditsUseOneDirectoryAndRepositoryRemovalPreservesIt() throws Exception {
        String token = "a".repeat(43);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.US_ASCII)));
        var runtime = new RuntimeConnection(UUID.randomUUID().toString(), "tenant", "local",
                "CODEX_APP_SERVER", hash, Instant.now());
        var entities = mock(EntityManager.class);
        var access = mock(BusinessResourceAccess.class);
        var service = new RuntimeConnectionService(entities, access, null, null, null, null, mock(PlatformTransactionManager.class));
        String auth = "Bearer " + token;
        when(entities.find(RuntimeConnection.class, runtime.id, LockModeType.PESSIMISTIC_WRITE)).thenReturn(runtime);
        when(access.requirePreservingDenial(Domain.tenant("tenant"), null, "运行时管理权限不足",
                "enterprise.agent-runtimes.write")).thenReturn(true);
        TypedQuery<RuntimeConnection> query = mock(TypedQuery.class, RETURNS_SELF);
        when(entities.createQuery(anyString(), eq(RuntimeConnection.class))).thenReturn(query);
        when(query.getResultList()).thenReturn(List.of(runtime));

        service.checkIn(runtime.id, auth, "/agent/first");
        service.checkIn(runtime.id, auth, "/agent/second");
        service.checkIn(runtime.id, auth, null);
        assertThat(RuntimeConnectionService.view(runtime, Instant.now()).localDirectory()).isEqualTo("/agent/second");

        service.update("tenant", runtime.id, new RuntimeConnectionController.Status(null, null, null,
                null, null, "/configured", null, null, null), null);
        runtime.repositoryId = UUID.randomUUID().toString();
        runtime.repositoryDirectory = "projects";
        var unmapped = service.update("tenant", runtime.id, new RuntimeConnectionController.Status(null, null, null,
                null, null, null, true, null, null), null);
        assertThat(unmapped.repositoryId()).isNull();
        assertThat(unmapped.localDirectory()).isEqualTo("/configured");
        service.checkIn(runtime.id, auth, "/from-agent");
        assertThat(runtime.localDirectory).isEqualTo("/configured");

        service.update("tenant", runtime.id, new RuntimeConnectionController.Status(null, null, null,
                null, null, null, null, true, null), null);
        service.checkIn(runtime.id, auth, "/from-agent");
        assertThat(runtime.localDirectory).isEqualTo("/from-agent");
    }

    @Test
    @SuppressWarnings("unchecked")
    void executionChoicesFollowTheLocalDirectoryWithinTheBoundRoot(@TempDir Path temp) throws Exception {
        UUID id = UUID.randomUUID();
        Path root = Files.createDirectory(temp.resolve("allowed")).toRealPath();
        Path chosen = Files.createDirectory(root.resolve("chosen"));
        var runtime = new RuntimeConnection(id.toString(), "tenant", "local", "CODEX_APP_SERVER", "", Instant.now());
        runtime.lastSeenAt = Instant.now();
        var entities = mock(EntityManager.class);
        TypedQuery<RuntimeConnection> query = mock(TypedQuery.class, RETURNS_SELF);
        when(entities.createQuery(anyString(), eq(RuntimeConnection.class))).thenReturn(query);
        when(query.getResultList()).thenReturn(List.of(runtime));
        var access = mock(RuntimeAccess.class);
        when(access.authorized("tenant", "owner")).thenReturn(java.util.Set.of(id));
        var registry = new LocalExecutionRuntimes(entities, new LocalExecutionRuntimes.Settings(
                List.of(new LocalExecutionRuntimes.Binding(id, root, "owner"))), access, mock(RemoteCodexChannel.class));

        runtime.localDirectory = chosen.toString();
        assertThat(registry.choices("tenant", "owner"))
                .containsExactly(new LocalExecutionRuntimes.Option(id, "local", chosen.toString(), 1));
        when(access.authorized("tenant", "owner")).thenReturn(java.util.Set.of());
        assertThat(registry.choices("tenant", "owner")).isEmpty();
        assertThat(registry.maxConcurrency("tenant", "owner", id)).isEmpty();
        when(access.authorized("tenant", "owner")).thenReturn(java.util.Set.of(id));
        runtime.localDirectory = temp.toString();
        assertThat(registry.choices("tenant", "owner")).isEmpty();
    }

    @Test
    void oldAndNewHeartbeatsReachTheSameDirectory() throws Exception {
        var service = mock(RuntimeConnectionService.class);
        var controller = new RuntimeCheckInController(service);
        var request = new MockHttpServletRequest();
        for (String field : List.of("defaultFilePath", "localDirectory")) {
            request.setAttribute(FieldValues.REQUEST_ATTRIBUTE, new FieldValues(Map.of(field, "/workspace")));
            assertThat(controller.checkIn("id", "auth", null, null, request).getStatusCode().value()).isEqualTo(204);
        }
        verify(service, times(2)).checkIn("id", "auth", "/workspace");
        request.setAttribute(FieldValues.REQUEST_ATTRIBUTE,
                new FieldValues(Map.of("defaultFilePath", "/first", "localDirectory", "/second")));
        assertThatThrownBy(() -> controller.checkIn("id", "auth", null, null, request))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoMoreInteractions(service);
    }
}
