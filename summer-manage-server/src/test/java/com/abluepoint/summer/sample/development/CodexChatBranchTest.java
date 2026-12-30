package com.abluepoint.summer.sample.development;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class CodexChatBranchTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final UUID parent = UUID.randomUUID();
    private final UUID child = UUID.randomUUID();
    private final ObjectNode indexed = json.createObjectNode().put("id", parent.toString())
            .put("source", "vscode").put("cwd", "/project").put("summerWriterBusy", true);
    // A different App Server reads a still-running turn as interrupted, even though
    // the native writer has not recorded an end and won't accept this lastTurnId.
    private final ObjectNode latest = json.createObjectNode().put("id", UUID.randomUUID().toString())
            .put("status", "interrupted").put("startedAt", Instant.now().getEpochSecond() - 60)
            .putNull("completedAt").putNull("durationMs");
    private final List<JsonNode> rows = new ArrayList<>(List.of(latest));
    private final List<String> forkedThrough = new ArrayList<>();
    private final CodexDesktopHistory history = new CodexDesktopHistory(Path.of("/project"), (receive, fault) -> {
        var connection = mock(CodexConnection.class);
        when(connection.send(any(), isNull())).thenAnswer(call -> {
            var request = json.valueToTree(call.getArgument(0));
            var method = request.path("method").asString();
            if ("initialized".equals(method)) return true;
            var params = request.path("params");
            var result = switch (method) {
                case "initialize", "thread/name/set" -> Map.of();
                case "summer/activeThreads" -> Map.of("ids", List.of());
                case "thread/list" -> {
                    assertThat(params.path("currentAccountOnly").asBoolean()).isTrue();
                    assertThat(params.path("includedThreadIds")).isEqualTo(json.valueToTree(List.of(parent.toString())));
                    yield Map.of("data", List.of(indexed));
                }
                case "thread/read" -> Map.of("thread", Map.of("id", parent.toString(),
                        "source", "vscode", "cwd", "/project", "status", Map.of("type", "notLoaded")));
                case "thread/turns/list" -> Map.of("data",
                        "desc".equals(params.path("sortDirection").asString()) ? rows : rows.reversed());
                case "thread/fork" -> {
                    forkedThrough.add(params.path("lastTurnId").asString());
                    yield Map.of("thread", Map.of("id", child.toString(), "forkedFromId", parent.toString(),
                            "source", "vscode", "cwd", "/project"));
                }
                default -> throw new AssertionError(method);
            };
            receive.accept(json.valueToTree(Map.of("id", request.path("id").asInt(), "result", result)));
            return true;
        });
        return connection;
    });

    @Test
    void aBusyFirstTurnIsNotAStoppedTurnOrAForkPoint() {
        var detail = history.read(parent);
        assertThat(detail.session().desktopRunning()).isTrue();
        assertThat(detail.turns().getFirst().status()).isEqualTo("DESKTOP_RUNNING");
        assertThat(detail.turns().getFirst().seconds()).isGreaterThanOrEqualTo(60);
        assertThatThrownBy(() -> history.createBranch(parent))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode().value()).isEqualTo(409);
                    assertThat(e.getReason()).contains("回合");
                });
        assertThat(forkedThrough).isEmpty();
    }

    @Test
    void aBusySubsequentTurnForksOnlyThroughThePreviousFinishedTurn() {
        var previous = UUID.randomUUID().toString();
        rows.add(json.createObjectNode().put("id", previous).put("status", "completed"));
        assertThat(history.read(parent).turns()).extracting(AgentExecutionSessions.Turn::status)
                .containsExactly("SUCCEEDED", "DESKTOP_RUNNING");
        assertThat(history.createBranch(parent).id()).isEqualTo(child);
        assertThat(forkedThrough).containsExactly(previous);
    }

    @Test
    void aConfirmedStopRemainsForkableWhileAnIdleWriterKeepsTheLock() {
        latest.put("completedAt", Instant.now().getEpochSecond()).put("durationMs", 0);
        var detail = history.read(parent);
        assertThat(detail.session().desktopRunning()).isFalse();
        assertThat(detail.turns().getFirst().status()).isEqualTo("INTERRUPTED");
        assertThat(history.createBranch(parent).id()).isEqualTo(child);
        assertThat(forkedThrough).containsExactly(latest.path("id").asString());
    }

    @Test
    void aMissingEndWithoutAWriterDoesNotClaimTheTurnIsStillRunningOrForkIt() {
        indexed.put("summerWriterBusy", false);
        var detail = history.read(parent);
        assertThat(detail.session().desktopRunning()).isFalse();
        assertThat(detail.turns().getFirst().status()).isEqualTo("UNKNOWN");
        assertThatThrownBy(() -> history.createBranch(parent))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        assertThat(forkedThrough).isEmpty();
    }

    @Test
    void aConfirmedZeroDurationIsEnoughWithoutACompletionTimestamp() {
        latest.put("durationMs", 0);
        assertThat(history.read(parent).turns().getFirst().status()).isEqualTo("INTERRUPTED");
        assertThat(history.createBranch(parent).id()).isEqualTo(child);
        assertThat(forkedThrough).containsExactly(latest.path("id").asString());
    }
}
