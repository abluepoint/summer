package com.abluepoint.summer.sample.development;

import static com.abluepoint.summer.sample.development.AgentRuntime.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class CodexProjectHistoryTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final UUID primary = UUID.randomUUID();
    private final UUID source = UUID.randomUUID();
    private final UUID excluded = UUID.randomUUID();
    private final AgentExecutionSessions.Owner owner = new AgentExecutionSessions.Owner("tenant", "alice");
    private final ExecutionProjects.Project project = new ExecutionProjects.Project(UUID.randomUUID(), "work",
            primary, "/projects/work", "repo", "work", 1, source);
    private final ObjectNode legacy = thread("/projects/work");
    private final ObjectNode explicit = thread("/projects/second").put("projectId", source.toString());
    private final ObjectNode outside = thread("/projects/other");
    private final ObjectNode misplaced = thread("/projects/other").put("projectId", source.toString());
    private final ObjectNode oldWorkspace = thread("/projects/default");
    private final ObjectNode current = thread("/projects/default");
    private final List<ObjectNode> all = List.of(legacy, explicit, outside, misplaced, oldWorkspace, current,
            thread("/projects/work").put("projectId", excluded.toString()), thread("/projects/work").put("ephemeral", true),
            thread("/projects/work").put("parentThreadId", id(legacy).toString()));
    private final List<UUID> reads = new ArrayList<>();
    private final ExecutionRuntimeDirectory directory = mock(ExecutionRuntimeDirectory.class);
    private final ExecutionProjects store = mock(ExecutionProjects.class);
    private final CodexAppServerRuntime runtime = mock(CodexAppServerRuntime.class);
    private boolean moved;
    private boolean changedDetail;

    private ObjectNode thread(String cwd) {
        return json.createObjectNode().put("id", UUID.randomUUID().toString()).put("cwd", cwd)
                .put("source", "vscode").put("threadSource", "user").put("updatedAt", 123);
    }

    private static UUID id(ObjectNode row) { return UUID.fromString(row.path("id").asString()); }

    private final CodexDesktopHistory history = new CodexDesktopHistory(Path.of("/projects/default"), null, (receive, fault) -> {
        var connection = mock(CodexConnection.class);
        when(connection.send(any(), isNull())).thenAnswer(call -> {
            var request = json.valueToTree(call.getArgument(0));
            var params = request.path("params");
            var method = request.path("method").asString();
            if (method.equals("initialized")) return true;
            var result = switch (method) {
                case "initialize", "summer/activeThreads" -> Map.of();
                case "project/list" -> Map.of("data", List.of(
                        Map.of("id", source, "name", "work", "roots", List.of(
                                Map.of("path", moved ? "/projects/moved" : "/projects/work"), Map.of("path", "/projects/second"))),
                        Map.of("id", excluded, "name", "other", "roots", List.of(Map.of("path", "/projects/other")))));
                case "thread/list" -> {
                    // Deliberately ignore includedThreadIds like old clients.
                    assertThat(params.path("currentAccountOnly").isBoolean()).isTrue();
                    if (params.path("currentAccountOnly").asBoolean()) yield Map.of("data", List.of(current));
                    if (!params.has("cursor")) yield Map.of("data", List.of(legacy), "nextCursor", "next");
                    yield Map.of("data", all.subList(1, all.size()));
                }
                case "thread/read" -> {
                    var thread = UUID.fromString(params.path("threadId").asString());
                    reads.add(thread);
                    var row = all.stream().filter(t -> id(t).equals(thread)).findFirst().orElseThrow().deepCopy();
                    if (changedDetail) row.put("projectId", excluded.toString());
                    yield Map.of("thread", row);
                }
                case "thread/turns/list" -> Map.of("data", List.of());
                default -> throw new AssertionError(method);
            };
            receive.accept(json.valueToTree(Map.of("id", request.path("id").asInt(), "result", result)));
            return true;
        });
        return connection;
    }, null, (id, path) -> source.equals(id) && path.equals(Path.of("/projects/second")));

    private AgentExecutionSessions sessions() {
        when(directory.configured()).thenReturn(true);
        when(directory.authorized("tenant", "alice")).thenReturn(Set.of(primary));
        when(directory.choices("tenant", "alice")).thenReturn(List.of(
                new ExecutionRuntimeDirectory.Option(primary, "primary", "/projects/default", 2)));
        when(directory.maxConcurrency("tenant", "alice", primary)).thenReturn(OptionalInt.of(2));
        when(runtime.remote()).thenReturn(true);
        when(runtime.available()).thenReturn(true);
        when(runtime.desktopAvailable()).thenReturn(true);
        when(runtime.primaryRuntimeId()).thenReturn(primary);
        when(runtime.provider()).thenReturn(Provider.CODEX_APP_SERVER);
        when(runtime.models(any())).thenReturn(ModelCatalog.EMPTY);
        when(runtime.execute(any(), any(), any())).thenReturn(new CompletableFuture<>());
        when(store.list(owner)).thenReturn(List.of(project));
        return new AgentExecutionSessions("tenant", Path.of("/projects/default"), runtime, true,
                "alice", history, directory, false, store);
    }

    @Test
    void matchesBothProjectFormatsButKeepsOtherAccountsOutOfTheDefaultWorkspace() {
        var sessions = sessions();
        var rows = sessions.list(owner, List.of(project)).sessions();
        assertThat(rows).extracting(AgentExecutionSessions.Summary::id)
                .containsExactlyInAnyOrder(id(legacy), id(explicit), id(current));
        assertThat(rows).filteredOn(s -> project.id().equals(s.projectId())).hasSize(2);
        assertThat(sessions.detail(owner, id(current)).session().projectId()).isNull();
        assertThat(sessions.detail(owner, id(legacy)).session().projectId()).isEqualTo(project.id());
        assertThat(history.read(id(explicit), project).session().workspace()).isEqualTo("/projects/second");
        for (var row : List.of(oldWorkspace, outside, misplaced, all.get(6), all.get(7), all.get(8)))
            assertThatThrownBy(() -> sessions.detail(owner, id(row))).hasMessageContaining("404");
        assertThatThrownBy(() -> history.read(id(current), project)).hasMessageContaining("404");
        assertThat(reads).containsExactly(id(current), id(legacy), id(explicit));
        changedDetail = true;
        assertThatThrownBy(() -> sessions.detail(owner, id(legacy))).hasMessageContaining("404");
    }

    @Test
    void resumesAnOlderAccountOnTheOriginalRuntimeThreadAndRootWithoutClientOverrides() {
        var sessions = sessions();
        var row = sessions.submit(owner, id(explicit), UUID.randomUUID(), "继续", null, null).session();
        assertThat(row.projectId()).isEqualTo(project.id());
        verify(runtime).execute(argThat(r -> r.workingDirectory().equals(Path.of("/projects/second"))
                        && r.resumeSession().orElseThrow().id().equals(id(explicit).toString())),
                any(), argThat(t -> t.runtimeId().equals(primary) && t.project().id().equals(source)));
    }

    @Test
    void resolvesDynamicProjectsWithoutAStoredMappingOrAPreviousList() {
        var sessions = sessions();
        when(store.list(owner)).thenReturn(List.of());
        var channel = new RemoteCodexChannel(primary.toString(), "tenant", "alice", "/projects/default",
                List.of("/projects/work"), List.of(source.toString()));
        when(runtime.remoteProjects(anyList())).thenAnswer(call -> channel.projects(call.getArgument(0)));
        assertThat(sessions.detail(owner, id(legacy)).session().projectId()).isEqualTo(source);
        when(runtime.remoteProjects(anyList())).thenReturn(List.of());
        assertThatThrownBy(() -> sessions.detail(owner, id(legacy))).hasMessageContaining("404");
        assertThat(reads).containsExactly(id(legacy));
    }

    @Test
    void resumesAnImportedProjectOnItsOwnConnectionAndChecksBusyWriters() {
        var sessions = sessions();
        var other = UUID.randomUUID();
        var binding = new ExecutionProjects.Project(project.id(), "other", other, "/projects/work", "repo", "work", 1, source);
        when(directory.authorized("tenant", "alice")).thenReturn(Set.of(other));
        when(directory.choices("tenant", "alice")).thenReturn(List.of(
                new ExecutionRuntimeDirectory.Option(other, "other", "/projects/work", 1)));
        when(directory.maxConcurrency("tenant", "alice", other)).thenReturn(OptionalInt.of(1));
        when(runtime.desktopHistory(other)).thenReturn(history);
        when(store.list(owner)).thenReturn(List.of(binding));
        legacy.put("summerWriterBusy", true);
        var listed = sessions.list(owner, List.of(binding)).sessions().stream()
                .filter(row -> id(legacy).equals(row.id())).findFirst().orElseThrow();
        assertThat(listed.runtimeId()).isEqualTo(other);
        assertThat(listed.projectHistory()).isTrue();
        assertThat(listed.readOnly()).isFalse();
        assertThat(listed.writerBusy()).isTrue();
        assertThatThrownBy(() -> sessions.submit(owner, id(legacy), UUID.randomUUID(), "继续", null, null,
                PermissionPolicy.ASK, TurnAttachments.EMPTY, null, null, binding)).hasMessageContaining("409");
        legacy.remove("summerWriterBusy");
        sessions.submit(owner, id(legacy), UUID.randomUUID(), "继续", null, null,
                PermissionPolicy.ASK, TurnAttachments.EMPTY, null, null, binding);
        verify(runtime).execute(argThat(r -> r.resumeSession().orElseThrow().id().equals(id(legacy).toString())),
                any(), argThat(t -> t.runtimeId().equals(other)));
    }

    @Test
    void rechecksTheOwnerRuntimeCatalogAndProjectBeforeReadingOrResuming() {
        var sessions = sessions();
        sessions.list(owner, List.of(project));
        moved = true;
        assertThatThrownBy(() -> sessions.detail(owner, id(explicit))).hasMessageContaining("404");
        moved = false;
        when(store.list(owner)).thenReturn(List.of());
        assertThatThrownBy(() -> sessions.submit(owner, id(legacy), UUID.randomUUID(), "继续", null, null))
                .hasMessageContaining("404");
        when(directory.authorized("tenant", "alice")).thenReturn(Set.of());
        assertThatThrownBy(() -> sessions.detail(owner, id(legacy))).hasMessageContaining("403");
        for (var other : List.of(new AgentExecutionSessions.Owner("tenant", "bob"),
                new AgentExecutionSessions.Owner("other", "alice"))) {
            assertThat(sessions.list(other).sessions()).isEmpty();
            assertThatThrownBy(() -> sessions.detail(other, id(legacy))).hasMessageContaining("404");
        }
        assertThat(reads).isEmpty();
        verify(runtime, never()).execute(any(), any(), any());
    }
}
