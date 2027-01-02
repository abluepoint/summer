package com.abluepoint.summer.sample.development;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RemoteProjectResumeTest {
    private final UUID runtime = UUID.randomUUID();
    private final UUID project = UUID.randomUUID();
    private final UUID chat = UUID.randomUUID();
    private final String workspace = "/projects/summer";
    private final String cwd = "/projects/codex-workspace";
    private final JsonMapper json = JsonMapper.builder().build();
    private final List<JsonNode> calls = new CopyOnWriteArrayList<>();
    private final ExecutionProjects store = mock(ExecutionProjects.class);
    private final AgentExecutionSessions.Owner owner = new AgentExecutionSessions.Owner("tenant", "alice");

    private AgentExecutionProfiles profiles(List<String> projects) throws Exception {
        var link = spy(new RemoteCodexChannel(runtime.toString(), "tenant", "alice", workspace, List.of("*"), projects));
        var channel = spy(link.addManaged(new ManagedRuntimeDirectory.ManagedAppServer(
                runtime.toString(), "pair", 1, workspace, "work", 6, 1234, "key", null, null)));
        channel.subscribe(UUID.randomUUID(), null);
        doReturn(channel).when(link).forExecution(any());
        doAnswer(call -> connection(call.getArgument(0))).when(channel).open(any(), any());
        var directory = mock(ExecutionRuntimeDirectory.class);
        when(directory.configured()).thenReturn(true);
        when(directory.authorized("tenant", "alice")).thenReturn(Set.of(runtime));
        when(directory.choices("tenant", "alice")).thenReturn(List.of(
                new ExecutionRuntimeDirectory.Option(runtime, "work", workspace, 6)));
        when(directory.maxConcurrency("tenant", "alice", runtime)).thenReturn(OptionalInt.of(6));
        when(store.list(owner)).thenReturn(List.of());
        return new AgentExecutionConfiguration().agentExecutionProfiles(
                directory, link, store, "", "", "", "", "", "", false, false, true);
    }

    @Test
    void restoresAnUnimportedDesktopProjectOutsideTheDefaultWorkspaceOnAnIdOnlyResume() throws Exception {
        try (var profiles = profiles(List.of("*"))) {
            var sessions = profiles.forOwner(owner);
            var lookup = new AgentProjectLookup(profiles, store);
            var turn = UUID.randomUUID();
            assertThat(lookup.projectForTurn(owner, chat, null)).isNull();
            var accepted = sessions.submit(owner, chat, turn, "你好", null, null);
            assertThat(accepted.session().projectId()).isEqualTo(project);
            assertThat(accepted.session().workspace()).isEqualTo(cwd);
            await().untilAsserted(() -> assertThat(sessions.detail(owner, chat).turns().getLast().status())
                    .isEqualTo("SUCCEEDED"));
            sessions.submit(owner, chat, turn, "你好", null, null);
            var next = lookup.projectForTurn(owner, chat, null);
            assertThat(next.id()).isEqualTo(project);
            sessions.submit(owner, chat, UUID.randomUUID(), "继续", null, null, AgentRuntime.PermissionPolicy.ASK,
                    TurnAttachments.EMPTY, null, null, next);
            await().untilAsserted(() -> assertThat(sessions.detail(owner, chat).turns().getLast().status())
                    .isEqualTo("SUCCEEDED"));
            assertThat(calls).extracting(c -> c.path("method").asString())
                    .containsExactly("thread/resume", "turn/start", "thread/resume", "turn/start");
            for (var call : calls) {
                var params = call.path("params");
                assertThat(params.path("threadId").asString()).isEqualTo(chat.toString());
                assertThat(params.path("runtimeWorkspaceRoots")).isEqualTo(json.valueToTree(List.of(cwd)));
            }
        }
    }

    @Test
    void refusesToResumeIfTheProjectLosesItsCodexMappingDuringTheHistoryRead() throws Exception {
        try (var profiles = profiles(List.of("*"))) {
            var manual = new ExecutionProjects.Project(project, "manual", runtime, workspace, null, null, 2);
            when(store.list(owner)).thenReturn(List.of()).thenReturn(List.of(manual));
            assertThatThrownBy(() -> profiles.forOwner(owner).submit(owner, chat, UUID.randomUUID(), "你好", null, null))
                    .isInstanceOfSatisfying(ResponseStatusException.class, failure -> {
                        assertThat(failure.getStatusCode().value()).isEqualTo(404);
                        assertThat(failure.getReason()).contains("项目").doesNotContain(cwd);
                    });
            assertThat(calls).isEmpty();
        }
    }

    @Test
    void neverTreatsAnUnapprovedDirectoryAsABusyChatOrOpensIt() throws Exception {
        try (var profiles = profiles(List.of())) {
            assertThatThrownBy(() -> profiles.forOwner(owner).submit(owner, chat, UUID.randomUUID(), "你好", null, null))
                    .isInstanceOfSatisfying(ResponseStatusException.class, failure -> {
                        assertThat(failure.getStatusCode().value()).isEqualTo(409);
                        assertThat(failure.getReason()).contains("目录").doesNotContain("正在执行", cwd);
                    });
            assertThat(calls).isEmpty();
        }
    }

    private CodexConnection connection(Consumer<JsonNode> receive) {
        // Keep runtime selection and workspace validation in the loop. The legacy thread has no projectId.
        var thread = Map.of("id", chat, "source", "vscode", "threadSource", "user", "updatedAt", 123, "cwd", cwd);
        var turnId = UUID.randomUUID();
        var connection = mock(CodexConnection.class);
        when(connection.send(any(), isNull())).thenAnswer(call -> {
            var rpc = json.valueToTree(call.getArgument(0));
            var method = rpc.path("method").asString();
            if (method.equals("initialized")) return true;
            if (method.equals("thread/resume") || method.equals("turn/start")) calls.add(rpc);
            var result = switch (method) {
                case "initialize", "summer/activeThreads" -> Map.of();
                case "project/list" -> Map.of("data", List.of(Map.of("id", project, "name", "codex-workspace",
                        "roots", List.of(Map.of("path", cwd)))));
                case "thread/list" -> Map.of("data", List.of(thread));
                case "thread/read" -> Map.of("thread", thread);
                case "thread/turns/list" -> Map.of("data", List.of());
                case "thread/resume" -> Map.of("thread", thread, "approvalPolicy", "on-request", "approvalsReviewer", "user",
                        "sandbox", Map.of("type", "workspaceWrite", "networkAccess", false, "writableRoots", List.of(cwd),
                                "excludeTmpdirEnvVar", true, "excludeSlashTmp", true));
                case "turn/start" -> Map.of("turn", Map.of("id", turnId));
                default -> throw new AssertionError(method);
            };
            receive.accept(json.valueToTree(Map.of("id", rpc.path("id"), "result", result)));
            if (method.equals("turn/start"))
                receive.accept(json.valueToTree(Map.of("method", "turn/completed", "params", Map.of("threadId", chat,
                        "turn", Map.of("id", turnId, "status", "completed")))));
            return true;
        });
        return connection;
    }
}
