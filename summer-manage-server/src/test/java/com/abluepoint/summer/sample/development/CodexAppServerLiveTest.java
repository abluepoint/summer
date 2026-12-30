package com.abluepoint.summer.sample.development;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import static com.abluepoint.summer.sample.development.AgentRuntime.*;
import static org.assertj.core.api.Assertions.assertThat;

/** Real Codex stdio and disk-backed thread persistence, with a loopback model fixture. */
@EnabledIfEnvironmentVariable(named = "SUMMER_CODEX_BINARY", matches = ".+")
@Timeout(45)
class CodexAppServerLiveTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @TempDir Path temp;

    @Test
    void installedCodexStreamsAndRecoversAThreadInANewProcess() throws Exception {
        Path root = temp.toRealPath();
        Path workspaces = Files.createDirectory(root.resolve("workspaces"));
        Path workspace = Files.createDirectory(workspaces.resolve("project"));
        Path home = Files.createDirectory(root.resolve("codex-home"));
        Process git = new ProcessBuilder("git", "init", "-q", workspace.toString()).start();
        assertThat(git.waitFor()).isZero();

        var requests = new CopyOnWriteArrayList<String>();
        var turns = new AtomicInteger();
        var secondStarted = new CountDownLatch(1);
        var finishSecond = new CountDownLatch(1);
        HttpServer provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/mock/responses", exchange -> {
            if (turns.get() == 1) {
                secondStarted.countDown();
                try {
                    if (!finishSecond.await(15, TimeUnit.SECONDS)) throw new IOException("Branch check timed out");
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    throw new IOException(stopped);
                }
            }
            respond(exchange, requests, turns);
        });
        provider.start();
        try {
            Files.writeString(home.resolve("config.toml"), """
                    model = "summer-protocol-fixture"
                    model_provider = "summer_fixture"

                    [model_providers.summer_fixture]
                    name = "Summer fixture"
                    base_url = "http://127.0.0.1:%d/mock"
                    env_key = "SUMMER_MOCK_CODEX_TOKEN"
                    wire_api = "responses"
                    request_max_retries = 0
                    stream_max_retries = 0
                    """.formatted(provider.getAddress().getPort()));
            var runtime = new CodexAppServerRuntime("probe", Path.of(System.getenv("SUMMER_CODEX_BINARY")),
                    workspace, home, CodexAppServerRuntime.Sandbox.READ_ONLY,
                    Map.of("PATH", System.getenv("PATH"), "SUMMER_MOCK_CODEX_TOKEN", "local-fixture"), List.of(),
                    new CodexAppServerRuntime.ActiveRuns(), ignored -> CodexPredictionConfig.parse(JSON.valueToTree(Map.of(
                            "is_enabled", true, "prompt", "Desktop fixture instructions", "prediction_reasoning_effort", "high"))));
            var firstEvents = new CopyOnWriteArrayList<RunEvent>();
            RunResult first = CodexAppServerRuntimeTest.await(runtime.execute(
                    request(workspace, "First turn: LocalResumeEvidence", Optional.empty(), "gpt-6-astra", "low"), firstEvents::add));
            assertThat(first).satisfies(result -> {
                assertThat(result.status()).isEqualTo(RunStatus.SUCCEEDED);
                assertThat(result.finalText()).contains("Local turn 1");
            });
            SessionRef session = ((SessionBound) firstEvents.getFirst().payload()).session();
            assertThat(firstEvents.stream().map(RunEvent::payload)).anyMatch(TextDelta.class::isInstance);

            var secondEvents = new CopyOnWriteArrayList<RunEvent>();
            var pending = runtime.execute(
                    request(workspace, "Resume and provide a second response", Optional.of(session), "gpt-5.6-sol", "high"), secondEvents::add);
            try {
                assertThat(secondStarted.await(10, TimeUnit.SECONDS)).isTrue();
                // Read through a different App Server while the original still owns its writer.
                var history = runtime.desktopHistory();
                var parent = UUID.fromString(session.id());
                assertThat(history.read(parent).turns()).hasSize(2);
                var branch = history.createBranch(parent);
                assertThat(branch.id()).isNotEqualTo(parent);
                assertThat(history.read(branch.id()).turns()).singleElement().satisfies(turn -> {
                    assertThat(turn.prompt()).contains("LocalResumeEvidence");
                    assertThat(turn.text()).contains("Local turn 1");
                });
            } finally {
                finishSecond.countDown();
            }
            RunResult second = CodexAppServerRuntimeTest.await(pending);
            assertThat(second.status()).isEqualTo(RunStatus.SUCCEEDED);
            assertThat(second.finalText()).contains("Local turn 2");
            assertThat(secondEvents.getFirst().payload()).isEqualTo(new SessionBound(session));
            assertThat(requests).hasSize(2);
            var firstPayload = JSON.readTree(requests.getFirst());
            var secondPayload = JSON.readTree(requests.getLast());
            assertThat(firstPayload.path("model").asString()).isEqualTo("gpt-6-astra");
            assertThat(firstPayload.path("reasoning").path("effort").asString()).isEqualTo("low");
            assertThat(secondPayload.path("model").asString()).isEqualTo("gpt-5.6-sol");
            assertThat(secondPayload.path("reasoning").path("effort").asString()).isEqualTo("high");
            assertThat(requests.getLast()).contains("LocalResumeEvidence", "Local turn 1");
            var source = new SourceTurn(session, second.sourceTurnId());
            assertThat(runtime.suggestNextMessage(source)).contains("Local turn 3");
            assertThat(runtime.suggestNextMessage(source)).contains("Local turn 3");
            assertThat(requests).hasSize(3);
            assertThat(requests.getLast()).contains("Local turn 2", "Desktop fixture instructions", "Return only JSON matching this schema");
        } finally {
            provider.stop(0);
        }
    }

    private static RunRequest request(Path workspace, String prompt, Optional<SessionRef> session, String model, String effort) {
        return new RunRequest(UUID.randomUUID(), workspace, "probe", prompt, session, Duration.ofSeconds(20), model, effort);
    }

    private static void respond(HttpExchange exchange, List<String> requests, AtomicInteger turns) throws IOException {
        try (exchange) {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            int turn = turns.incrementAndGet();
            String text = turn == 3 ? "{\"suggestion\":\"Local turn 3\"}" : "Local turn " + turn;
            String messageId = "msg_summer_" + turn;
            Map<String, Object> answer = Map.of("id", messageId, "type", "message", "role", "assistant",
                    "status", "completed", "content", List.of(Map.of("type", "output_text", "text", text,
                            "annotations", List.of())));
            Map<String, Object> started = Map.of("id", messageId, "type", "message", "role", "assistant",
                    "status", "in_progress", "content", List.of());
            String responseId = "resp_summer_" + turn;
            String stream = event("response.created", Map.of("response", Map.of("id", responseId)))
                    + event("response.output_item.added", Map.of("output_index", 0, "item", started))
                    + event("response.output_text.delta", Map.of("item_id", messageId, "output_index", 0,
                            "content_index", 0, "delta", text))
                    + event("response.output_item.done", Map.of("output_index", 0, "item", answer))
                    + event("response.completed", Map.of("response", Map.of("id", responseId, "status", "completed",
                            "output", List.of(answer))));
            byte[] body = stream.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    private static String event(String type, Map<String, ?> fields) {
        var event = new java.util.HashMap<String, Object>(fields);
        event.put("type", type);
        return "event: " + type + "\ndata: " + JSON.writeValueAsString(event) + "\n\n";
    }
}
