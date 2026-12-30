package com.abluepoint.summer.sample.development;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static com.abluepoint.summer.sample.development.AgentRuntime.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledOnOs({OS.LINUX, OS.MAC})
@Timeout(20)
class CodexAppServerRuntimeTest {
    @TempDir Path temp;
    private Path root;
    private Path work;
    private Path home;
    private CodexAppServerRuntime runtime;

    @BeforeEach
    void setup() throws Exception {
        root = Files.createDirectory(temp.resolve("workspaces"));
        work = Files.createDirectory(root.resolve("project"));
        home = Files.createDirectory(temp.resolve("codex-home"));
        String classpath = Stream.of(ScriptedCodex.class, JsonFactory.class, JsonMapper.class, JsonProperty.class)
                .map(CodexAppServerRuntimeTest::classpath)
                .collect(Collectors.joining(File.pathSeparator));
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        Path executable = Files.writeString(temp.resolve("codex"), "#!/bin/sh\nexec " + quote(java.toString())
                + " -cp " + quote(classpath) + " " + ScriptedCodex.class.getName() + " \"$@\"\n");
        assertThat(executable.toFile().setExecutable(true)).isTrue();
        runtime = new CodexAppServerRuntime("test", executable, root, home,
                CodexAppServerRuntime.Sandbox.WORKSPACE_WRITE, Map.of(), List.of(), new CodexAppServerRuntime.ActiveRuns(),
                ignored -> Optional.of(new CodexPredictionConfig("  Desktop schema fixture\n", "medium", Set.of())));
    }

    @Test
    void readsConfiguredDefaultsAndPaginatedModelEfforts() {
        ModelCatalog catalog = runtime.models();
        assertThat(catalog.defaultModel()).isEqualTo("model-b");
        assertThat(catalog.defaultEffort()).isEqualTo("high");
        assertThat(catalog.options()).extracting(ModelOption::model).containsExactly("model-a", "model-b");
        assertThat(catalog.options()).extracting(ModelOption::supportsFast).containsExactly(false, true);
        assertThat(catalog.options().getLast().efforts()).containsExactly("low", "high", "max", "future.V2");
        assertThat(catalog.options().getLast().defaultServiceTier()).isEqualTo("elastic-v2");
        assertThat(catalog.options().getLast().serviceTiers()).extracting(ServiceTier::id)
                .containsExactly("priority", "elastic-v2");
        assertThat(catalog.accepts("model-b", "future.V2", "elastic-v2")).isTrue();
        assertThat(catalog.accepts("model-b", "high", "default")).isTrue();
        assertThat(catalog.accepts("model-b", "ultra", "elastic-v2")).isFalse();
        assertThat(catalog.accepts("model-a", null, "elastic-v2")).isFalse();
    }

    @Test
    void samplesTheExpectedProviderTurnOnceAndDropsMismatchedReplies() {
        var session = new SessionRef(Provider.CODEX_APP_SERVER, "thread_test");
        var source = new SourceTurn(session, "turn_test");
        assertThat(runtime.suggestNextMessage(source)).contains("运行回归测试");
        assertThat(runtime.suggestNextMessage(source)).contains("运行回归测试");
        assertThat(runtime.suggestNextMessage(new SourceTurn(session, "earlier"))).isEmpty();
    }

    @Test
    void newAndResumedTurnsStreamInOrderAndReadCompleteText() throws Exception {
        var events = new CopyOnWriteArrayList<RunEvent>();
        RunResult first = await(runtime.execute(request("normal", Optional.empty()), events::add));
        assertThat(first.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(first.finalText()).contains("first 完成");
        assertThat(events).extracting(RunEvent::sequence).containsExactly(1L, 2L, 3L, 4L, 5L, 6L);
        SessionRef session = ((SessionBound) events.getFirst().payload()).session();
        assertThat(events.get(1).payload()).isEqualTo(new StepChanged("progress", "commentary", "正在检查", StepState.SUCCEEDED));
        assertThat(events.get(2).payload()).isEqualTo(new TextDelta("assistant", "first"));
        assertThat(events.get(3).payload()).isEqualTo(new StepChanged("command", "command", "运行命令", StepState.RUNNING));
        assertThat(events.getLast().payload()).isEqualTo(new ContextUsage(209000, 258400));
        assertThat(events.get(4).payload()).isEqualTo(new StepChanged("command", "command", "运行命令", StepState.FAILED));

        events.clear();
        RunResult next = await(runtime.execute(new RunRequest(UUID.randomUUID(), work, "test", "normal",
                Optional.of(session), Duration.ofSeconds(10), "model-b", "high", List.of(), PermissionPolicy.ASK, "priority"), events::add));
        assertThat(next.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(next.finalText()).contains("resumed 完成");
        assertThat(Files.readString(work.resolve("service-tier"))).isEqualTo("priority");
        assertThat(events.getFirst().payload()).isEqualTo(new SessionBound(session));
    }

    @Test
    void streamsQuestionsFeedbackAndDotRepliesWithoutRepeatingTheOriginalRequest() throws Exception {
        var events = new CopyOnWriteArrayList<RunEvent>();
        var result = await(runtime.execute(request("conversation", Optional.empty()), events::add));
        assertThat(result.finalText()).contains("最终答复");
        assertThat(events).extracting(RunEvent::payload).containsExactly(
                new SessionBound(new SessionRef(Provider.CODEX_APP_SERVER,"thread_test")),
                new StepChanged("earlier","notice","已完成检查",StepState.SUCCEEDED),
                new StepChanged("q","question","需要发布吗？",StepState.SUCCEEDED),
                new StepChanged("f","feedback","仅本机",StepState.SUCCEEDED),
                new StepChanged("incoming","dot","追加核对",StepState.SUCCEEDED),
                new StepChanged("outgoing","dotReply","已核对",StepState.SUCCEEDED));
    }

    @Test
    void waitsForTheWriterBeforeSendingTheFollowup() throws Exception {
        var events = new LinkedBlockingQueue<RunEvent>();
        assertThat(await(runtime.execute(request("normal", Optional.empty()), events::add)).status())
                .isEqualTo(RunStatus.SUCCEEDED);
        var session = event(events, SessionBound.class).session();
        Files.createFile(work.resolve("busy-once"));
        var request = new RunRequest(UUID.randomUUID(), work, "test", "normal", Optional.of(session),
                Duration.ofSeconds(10), "model-b", "high", List.of(), PermissionPolicy.ASK);
        var resumed = new CopyOnWriteArrayList<RunEvent>();
        assertThat(await(runtime.execute(request, resumed::add)).finalText()).contains("resumed 完成");
        assertThat(resumed.stream().map(RunEvent::payload).limit(3)).containsExactly(
                new StepChanged("resume-" + request.runId(), "runtime", "等待会话写入权", StepState.RUNNING),
                new StepChanged("resume-" + request.runId(), "runtime", "等待会话写入权", StepState.SUCCEEDED),
                new SessionBound(session));
    }

    @Test
    void resumesTheSameThreadWithTheSelectedPolicyInBothDirections() throws Exception {
        Optional<SessionRef> session = Optional.empty();
        for (var policy : List.of(PermissionPolicy.AUTO_REVIEW, PermissionPolicy.FULL_ACCESS, PermissionPolicy.ASK)) {
            Files.writeString(work.resolve("expected-policy"), policy.name());
            boolean resumed = session.isPresent();
            var request = new RunRequest(UUID.randomUUID(), work, "test", "normal", session, Duration.ofSeconds(10),
                    resumed ? "model-b" : null, resumed ? "high" : null, List.of(), policy);
            var events = new LinkedBlockingQueue<RunEvent>();
            assertThat(await(runtime.execute(request, events::add)).status()).isEqualTo(RunStatus.SUCCEEDED);
            session = Optional.of(event(events, SessionBound.class).session());
        }
    }

    @Test
    void explicitApprovalsPreserveWireIdsAndRejectUnsupportedRequests() throws Exception {
        var events = new LinkedBlockingQueue<RunEvent>();
        var request = request("approval", Optional.empty());
        var running = runtime.execute(request, events::add);
        InteractionRequested command = event(events, InteractionRequested.class);
        assertThat(command.interaction()).isEqualTo(new ApprovalRequest("COMMAND_EXECUTION", "printf hello"));
        assertThat(running.toCompletableFuture()).isNotDone();
        assertThat(await(runtime.respond(request.runId(), command.interactionId(), new Answers(Map.of()))))
                .isEqualTo(ControlReceipt.INVALID_RESPONSE);
        assertThat(await(runtime.respond(request.runId(), command.interactionId(), ApprovalDecision.APPROVE_ONCE)))
                .isEqualTo(ControlReceipt.ACCEPTED);
        assertThat(await(runtime.respond(request.runId(), command.interactionId(), ApprovalDecision.APPROVE_ONCE)))
                .isEqualTo(ControlReceipt.ALREADY_APPLIED);
        assertThat(await(runtime.respond(request.runId(), command.interactionId(), ApprovalDecision.DENY)))
                .isEqualTo(ControlReceipt.CONFLICT);

        InteractionClosed closed = event(events, InteractionClosed.class);
        assertThat(closed).isEqualTo(new InteractionClosed(command.interactionId(), InteractionEnd.ANSWERED));
        InteractionRequested patch = event(events, InteractionRequested.class);
        assertThat(patch.interaction()).isEqualTo(new ApprovalRequest("FILE_CHANGE", "add example.txt"));
        assertThat(await(runtime.respond(request.runId(), patch.interactionId(), ApprovalDecision.DENY)))
                .isEqualTo(ControlReceipt.ACCEPTED);
        var network = event(events, InteractionRequested.class);
        assertThat(network.interaction()).isEqualTo(new ApprovalRequest("NETWORK_ACCESS", "https · example.com"));
        assertThat(await(runtime.respond(request.runId(), network.interactionId(), ApprovalDecision.DENY)))
                .isEqualTo(ControlReceipt.ACCEPTED);
        var outside = event(events, InteractionRequested.class);
        assertThat(outside.interaction()).isEqualTo(new ApprovalRequest("FILE_CHANGE",
                "update " + work.toRealPath().resolveSibling("outside.txt")));
        assertThat(await(runtime.respond(request.runId(), outside.interactionId(), ApprovalDecision.DENY)))
                .isEqualTo(ControlReceipt.ACCEPTED);
        assertThat(await(running).status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(await(runtime.respond(request.runId(), patch.interactionId(), ApprovalDecision.DENY)))
                .isEqualTo(ControlReceipt.INACTIVE);
    }

    @Test
    void externalJournalCommandNeedsAnExplicitDecisionEveryTime() throws Exception {
        var events = new LinkedBlockingQueue<RunEvent>();
        var request = request("journal", Optional.empty());
        var running = runtime.execute(request, events::add);
        String command = ScriptedCodex.journalCommand(work.toRealPath().getParent());
        for (var decision : List.of(ApprovalDecision.DENY, ApprovalDecision.APPROVE_ONCE)) {
            var approval = event(events, InteractionRequested.class);
            assertThat(approval.interaction()).isEqualTo(new ApprovalRequest("COMMAND_EXECUTION", command));
            assertThat(await(runtime.respond(request.runId(), approval.interactionId(), decision)))
                    .isEqualTo(ControlReceipt.ACCEPTED);
        }
        assertThat(await(running).status()).isEqualTo(RunStatus.SUCCEEDED);
    }

    @Test
    void interruptAcknowledgementPrecedesTerminalAndBlocksConcurrentWorkspaceUse() throws Exception {
        var events = new LinkedBlockingQueue<RunEvent>();
        var request = request("interrupt", Optional.empty());
        var running = runtime.execute(request, events::add);
        event(events, TextDelta.class);
        assertThatThrownBy(() -> runtime.execute(request("normal", Optional.empty()), ignored -> {}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(await(runtime.interrupt(request.runId()))).isEqualTo(ControlReceipt.ACCEPTED);
        assertThat(running.toCompletableFuture()).isNotDone();
        Files.createFile(work.resolve("release"));
        assertThat(await(running).status()).isEqualTo(RunStatus.INTERRUPTED);
        assertThat(await(runtime.interrupt(request.runId()))).isEqualTo(ControlReceipt.INACTIVE);
    }

    @Test
    void enforcesTheConfiguredLimitAndReleasesSlotsAfterCompletion() throws Exception {
        var connection = UUID.randomUUID();
        var first = request("interrupt", Optional.empty());
        var second = request("interrupt", Optional.empty());
        var firstEvents = new LinkedBlockingQueue<RunEvent>();
        var secondEvents = new LinkedBlockingQueue<RunEvent>();
        assertThat(runtime.currentConcurrency(connection, work)).isZero();
        var firstRun = runtime.execute(first, firstEvents::add, connection, 2);
        assertThat(runtime.currentConcurrency(connection, work)).isOne();
        var secondRun = runtime.execute(second, secondEvents::add, connection, 2);
        event(firstEvents, TextDelta.class);
        event(secondEvents, TextDelta.class);
        assertThat(runtime.currentConcurrency(connection, work)).isEqualTo(2);
        assertThat(runtime.currentConcurrency(UUID.randomUUID(), work)).isZero();

        assertThatThrownBy(() -> runtime.execute(request("normal", Optional.empty()), ignored -> {}, connection, 2))
                .isInstanceOf(java.util.concurrent.RejectedExecutionException.class);
        assertThatThrownBy(() -> runtime.execute(request("normal", Optional.empty()), ignored -> {}, UUID.randomUUID(), 2))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(await(runtime.interrupt(first.runId()))).isEqualTo(ControlReceipt.ACCEPTED);
        assertThat(await(runtime.interrupt(second.runId()))).isEqualTo(ControlReceipt.ACCEPTED);
        Files.createFile(work.resolve("release"));
        assertThat(await(firstRun).status()).isEqualTo(RunStatus.INTERRUPTED);
        assertThat(await(secondRun).status()).isEqualTo(RunStatus.INTERRUPTED);
        assertThat(runtime.currentConcurrency(connection, work)).isZero();
        assertThat(await(runtime.execute(request("normal", Optional.empty()), ignored -> {}, connection, 1)).status())
                .isEqualTo(RunStatus.SUCCEEDED);
    }

    @Test
    void finishMayWinTheRaceWithAnAcknowledgedInterrupt() throws Exception {
        var events = new LinkedBlockingQueue<RunEvent>();
        var request = request("race", Optional.empty());
        var running = runtime.execute(request, events::add);
        event(events, TextDelta.class);
        assertThat(await(runtime.interrupt(request.runId()))).isEqualTo(ControlReceipt.ACCEPTED);
        Files.createFile(work.resolve("release"));
        assertThat(await(running).status()).isEqualTo(RunStatus.SUCCEEDED);
    }

    @Test
    void identifiesBridgeRejectionOnlyWhenOpeningTheThread() throws Exception {
        Files.writeString(work.resolve("expected-policy"), "FULL_ACCESS");
        var marker = work.resolve("fixture-reject-open");
        Files.writeString(marker, "Operation outside the approved Codex runtime");
        var request = new RunRequest(UUID.randomUUID(), work, "test", "normal", Optional.empty(),
                Duration.ofSeconds(10), null, null, List.of(), PermissionPolicy.FULL_ACCESS);
        var events = new LinkedBlockingQueue<RunEvent>();
        var refused = await(runtime.execute(request, events::add));
        assertThat(refused.status()).isEqualTo(RunStatus.FAILED);
        assertThat(refused.failure().orElseThrow().message()).contains("请求批准", "目录", "未执行");
        assertThat(refused.sourceTurnId()).isNull();
        assertThat(events).noneMatch(event -> event.payload() instanceof SessionBound);
        Files.writeString(marker, "different error");
        assertThat(await(runtime.execute(request, events::add)).failure().orElseThrow().code())
                .isEqualTo(FailureCode.RUNTIME_ERROR);
    }

    @Test
    void rejectsAChangedSandboxBeforeSendingThePrompt() throws Exception {
        Files.createFile(work.resolve("fixture-widened-sandbox"));
        RunResult result = await(runtime.execute(request("normal", Optional.empty()), ignored -> {}));
        assertThat(result.status()).isEqualTo(RunStatus.FAILED);
        assertThat(result.failure().orElseThrow().code()).isEqualTo(FailureCode.PROTOCOL_ERROR);
        assertThat(work.resolve("fixture-received-prompt")).doesNotExist();
    }

    @Test
    void activeTurnCanWaitForApprovalBeyondTheStartupTimeout() throws Exception {
        var events = new LinkedBlockingQueue<RunEvent>();
        var request = new RunRequest(UUID.randomUUID(), work, "test", "wait-for-approval", Optional.empty(), Duration.ofSeconds(2));
        var running = runtime.execute(request, events::add);
        InteractionRequested approval = event(events, InteractionRequested.class);
        assertThat(approval.expiresAt()).isAfter(Instant.now().plusSeconds(60));
        assertThatThrownBy(() -> running.toCompletableFuture().get(2500, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
        assertThat(await(runtime.respond(request.runId(), approval.interactionId(), ApprovalDecision.APPROVE_ONCE)))
                .isEqualTo(ControlReceipt.ACCEPTED);
        assertThat(await(running).status()).isEqualTo(RunStatus.SUCCEEDED);
    }

    @Test
    void timesOutWhenRuntimeDoesNotInitialize() throws Exception {
        Files.createFile(work.resolve("fixture-hold-initialize"));
        var request = new RunRequest(UUID.randomUUID(), work, "test", "normal", Optional.empty(), Duration.ofSeconds(2));
        assertThat(await(runtime.execute(request, ignored -> {})).status()).isEqualTo(RunStatus.TIMED_OUT);
    }

    @Test
    void distinguishesPreSubmissionFailuresAndUnknownExecutionWithoutRetry() throws Exception {
        var failedResume = request("normal", Optional.of(new SessionRef(Provider.CODEX_APP_SERVER, "missing")));
        assertThat(await(runtime.execute(failedResume, ignored -> {})).failure().orElseThrow().code())
                .isEqualTo(FailureCode.SESSION_UNAVAILABLE);
        RunResult lost = await(runtime.execute(request("drop", Optional.empty()), ignored -> {}));
        assertThat(lost.status()).isEqualTo(RunStatus.UNKNOWN);
        assertThat(lost.failure().orElseThrow().code()).isEqualTo(FailureCode.CONNECTION_LOST);
        assertThat(Files.readString(work.resolve("submissions"))).isEqualTo("1");
        RunResult invalid = await(runtime.execute(request("invalid", Optional.empty()), ignored -> {}));
        assertThat(invalid.status()).isEqualTo(RunStatus.UNKNOWN);
        assertThat(invalid.failure().orElseThrow().code()).isEqualTo(FailureCode.PROTOCOL_ERROR);
    }

    @Test
    void importedProjectAllowsOnlyItsExactCanonicalDirectoryForThatRun() throws Exception {
        Path mapped = Files.createDirectory(temp.resolve("imported")).toRealPath();
        var source = new CodexDesktopHistory.Source(UUID.randomUUID(), "imported", List.of(mapped.toString()));
        var request = new RunRequest(UUID.randomUUID(), mapped, "test", "normal", Optional.empty(), Duration.ofSeconds(10));
        var connection = UUID.randomUUID();
        assertThatThrownBy(() -> runtime.execute(request, ignored -> {})).isInstanceOf(IllegalArgumentException.class);
        assertThat(await(runtime.execute(request, ignored -> {}, connection, 1, source)).status()).isEqualTo(RunStatus.SUCCEEDED);
        for (Path other : List.of(Files.createDirectory(mapped.resolve("child")), home.toRealPath(),
                Files.createSymbolicLink(temp.resolve("alias"), mapped))) {
            var outside = new RunRequest(UUID.randomUUID(), other, "test", "normal", Optional.empty(), Duration.ofSeconds(10));
            assertThatThrownBy(() -> runtime.execute(outside, ignored -> {}, connection, 1, source)).isInstanceOf(IllegalArgumentException.class);
        }
        var privateDir = new CodexDesktopHistory.Source(UUID.randomUUID(), "private", List.of(home.toRealPath().toString()));
        var forbidden = new RunRequest(UUID.randomUUID(), home.toRealPath(), "test", "normal", Optional.empty(), Duration.ofSeconds(10));
        assertThatThrownBy(() -> runtime.execute(forbidden, ignored -> {}, connection, 1, privateDir)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> runtime.execute(request, ignored -> {})).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsForeignSessionAndSymlinkedWorkspace() throws Exception {
        var firstEvents = new LinkedBlockingQueue<RunEvent>();
        assertThat(await(runtime.execute(request("normal", Optional.empty()), firstEvents::add)).status())
                .isEqualTo(RunStatus.SUCCEEDED);
        var session = event(firstEvents, SessionBound.class).session();
        Path other = Files.createDirectory(root.resolve("other"));
        var wrongWorkspace = new RunRequest(UUID.randomUUID(), other, "test", "normal", Optional.of(session),
                Duration.ofSeconds(10));
        assertThat(await(runtime.execute(wrongWorkspace, ignored -> {})).failure().orElseThrow().code())
                .isEqualTo(FailureCode.SESSION_UNAVAILABLE);
        Path escaped = Files.createSymbolicLink(root.resolve("escaped"), home);
        var outside = new RunRequest(UUID.randomUUID(), escaped, "test", "normal", Optional.empty(), Duration.ofSeconds(10));
        assertThatThrownBy(() -> runtime.execute(outside, ignored -> {})).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void failedEventConsumerInterruptsAndReportsDeliveryFailure() throws Exception {
        var request = request("delivery-failure", Optional.empty());
        var running = runtime.execute(request, event -> {
            if (event.payload() instanceof TextDelta) throw new IllegalStateException("sink rejected event");
        });
        RunResult result = await(running);
        assertThat(result.status()).isEqualTo(RunStatus.FAILED);
        assertThat(result.failure().orElseThrow().code()).isEqualTo(FailureCode.EVENT_DELIVERY_FAILED);
        assertThat(Files.isRegularFile(work.resolve("interrupt-received"))).isTrue();
    }

    private RunRequest request(String prompt, Optional<SessionRef> session) {
        return new RunRequest(UUID.randomUUID(), work, "test", prompt, session, Duration.ofSeconds(10));
    }

    static <T> T await(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static <E extends Event> E event(BlockingQueue<RunEvent> queue, Class<E> type) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < deadline) {
            var next = queue.poll(200, TimeUnit.MILLISECONDS);
            if (next != null && type.isInstance(next.payload())) return type.cast(next.payload());
        }
        throw new AssertionError("Expected event " + type.getName());
    }

    private static String classpath(Class<?> type) {
        try {
            return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        } catch (Exception invalid) {
            throw new IllegalArgumentException(invalid);
        }
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }
}

/** A subprocess fixture that exercises the app-server wire contract, independent of adapter internals. */
final class ScriptedCodex {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String THREAD = "thread_test";
    private static final String TURN = "turn_test";
    private final BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
    private final PrintWriter output = new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
    private final Path session = Path.of(System.getenv("CODEX_HOME"), "session");
    private final String cwd = Path.of("").toAbsolutePath().normalize().toString();

    public static void main(String[] args) throws Exception {
        check(List.of(args).equals(List.of("app-server", "--listen", "stdio://")));
        new ScriptedCodex().serve();
    }

    private void serve() throws Exception {
        var initialize = expect("initialize");
        if (Files.exists(Path.of("fixture-hold-initialize"))) {
            check(read() == null);
            return;
        }
        reply(initialize, Map.of());
        expect("initialized");
        JsonNode open = read();
        if ("thread/resume".equals(open.path("method").asString())) {
            check(initialize.path("params").path("capabilities").path("experimentalApi").asBoolean());
            String thread = open.path("params").path("threadId").asString();
            reply(open, Map.of("thread", Map.of("id", thread)));
            var sample = expect("thread/sample");
            var params = sample.path("params");
            check("  Desktop schema fixture\n".equals(params.path("prompt").asString()));
            check("medium".equals(params.path("effort").asString()));
            check(thread.equals(params.path("threadId").asString()) && params.path("disableMcp").asBoolean());
            if (TURN.equals(params.path("expectedTurnId").asString())) Files.createFile(Path.of("sampled-once"));
            reply(sample, Map.of("text", "{\"suggestion\":\"运行回归测试\",\"confidence_score\":0.9}", "sourceTurnId", TURN));
            return;
        }
        if ("config/read".equals(open.path("method").asString())) {
            reply(open, Map.of("config", Map.of("model", "model-b", "model_reasoning_effort", "high")));
            reply(expect("model/list"), Map.of("data", List.of(Map.of("model", "model-a")), "nextCursor", "page2"));
            var next = expect("model/list");
            check(next.path("params").path("cursor").asString().equals("page2"));
            reply(next, Map.of("data", List.of(Map.of("model", "model-b", "defaultReasoningEffort", "low",
                    "defaultServiceTier", "elastic-v2",
                    "serviceTiers", List.of(Map.of("id", "priority"), Map.of("id", "elastic-v2", "name", "Elastic")),
                    "supportedReasoningEfforts", List.of(Map.of("reasoningEffort", "low"), Map.of("reasoningEffort", "high"),
                            Map.of("reasoningEffort", "max"), Map.of("reasoningEffort", "future.V2"),
                            Map.of("reasoningEffort", "max"))))));
            return;
        }
        boolean resuming = open.path("method").asString().equals("thread/read");
        if (resuming) {
            if (!Files.exists(session) || !open.path("params").path("threadId").asString().equals(THREAD)) {
                send(Map.of("id", open.path("id"), "error", Map.of("code", -32600, "message", "not found")));
                return;
            }
            reply(open, Map.of("thread", Map.of("id", THREAD, "cwd", Files.readString(session))));
            open = read();
            if (open == null) return;
            if (Files.deleteIfExists(Path.of("busy-once"))) {
                check("thread/resume".equals(open.path("method").asString()));
                send(Map.of("id", open.path("id"), "error", Map.of("code", -32600,
                        "message", "thread " + THREAD + " already has an active writer")));
                open = expect("thread/resume");
            }
        }
        check(open.path("method").asString().equals(resuming ? "thread/resume" : "thread/start"));
        JsonNode options = open.path("params");
        check(options.path("cwd").asString().equals(cwd));
        Path marker = Path.of("expected-policy");
        String policy = Files.exists(marker) ? Files.readString(marker) : "ASK";
        boolean full = policy.equals("FULL_ACCESS");
        String approvals = full ? "never" : "on-request";
        String reviewer = policy.equals("AUTO_REVIEW") ? "auto_review" : "user";
        check(options.path("approvalPolicy").asString().equals(approvals));
        check(options.path("approvalsReviewer").asString().equals(reviewer));
        check(options.path("sandbox").asString().equals(full ? "danger-full-access" : "workspace-write"));
        if (Files.exists(Path.of("fixture-reject-open"))) {
            send(Map.of("id", open.path("id"), "error", Map.of("code", -32000,
                    "message", Files.readString(Path.of("fixture-reject-open")))));
            return;
        }
        if (!full) check(options.path("config").path("sandbox_workspace_write").path("exclude_slash_tmp").asBoolean());
        boolean widened = Files.exists(Path.of("fixture-widened-sandbox"));
        reply(open, Map.of("thread", Map.of("id", THREAD, "cwd", cwd),
                "approvalPolicy", approvals, "approvalsReviewer", reviewer,
                "sandbox", full ? Map.of("type", "dangerFullAccess") : Map.of("type", "workspaceWrite", "networkAccess", widened, "writableRoots", List.of(),
                        "excludeTmpdirEnvVar", true, "excludeSlashTmp", true)));
        JsonNode start = expect("turn/start");
        if (widened) Files.createFile(Path.of("fixture-received-prompt"));
        check(start.path("params").path("threadId").asString().equals(THREAD));
        String prompt = start.path("params").path("input").get(0).path("text").asString();
        if (prompt.equals("normal") && resuming) {
            check("model-b".equals(start.path("params").path("model").asString()));
            check("high".equals(start.path("params").path("effort").asString()));
            if (start.path("params").has("serviceTierForTurn")) {
                Files.writeString(Path.of("service-tier"), start.path("params").path("serviceTierForTurn").asString());
            }
        } else {
            check(!start.path("params").has("model") && !start.path("params").has("effort"));
        }
        if (prompt.equals("drop")) {
            Files.writeString(Path.of("submissions"), "1", java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND);
            return;
        }
        if (prompt.equals("invalid")) {
            output.println("{malformed");
            return;
        }
        notify("turn/started", Map.of("threadId", THREAD, "turn", turn("inProgress")));
        if (!prompt.equals("normal")) reply(start, Map.of("turn", turn("inProgress")));
        switch (prompt) {
            case "normal" -> {
                String text = resuming ? "resumed" : "first";
                var progress = Map.of("type", "agentMessage", "id", "progress", "phase", "commentary");
                item("item/started", progress);
                notify("item/agentMessage/delta", Map.of("threadId", THREAD, "turnId", TURN, "itemId", "progress", "delta", "正在检查"));
                item("item/completed", Map.of("type", "agentMessage", "id", "progress", "phase", "commentary", "text", "正在检查"));
                delta(text);
                item("item/started", Map.of("id", "command", "type", "commandExecution", "status", "inProgress"));
                item("item/completed", Map.of("id", "command", "type", "commandExecution", "status", "completed", "exitCode", 1));
                item("item/completed", Map.of("id", "assistant", "type", "agentMessage", "text", text + " 完成"));
                var usage = Map.of("last", Map.of("totalTokens", 209000),
                        "total", Map.of("totalTokens", 400000), "modelContextWindow", 258400);
                notify("thread/tokenUsage/updated", Map.of("threadId", THREAD, "turnId", "old-turn", "tokenUsage", usage));
                notify("thread/tokenUsage/updated", Map.of("threadId", THREAD, "turnId", TURN, "tokenUsage", usage));
                Files.writeString(session, cwd);
                finish("completed");
                reply(start, Map.of("turn", turn("completed")));
            }
            case "conversation" -> {
                item("item/completed", Map.of("id","u","type","userMessage","content",List.of(Map.of("type","text","text",prompt))));
                item("item/completed", Map.of("id","earlier","type","agentMessage","phase","final_answer","text","已完成检查"));
                var question = Map.of("type","agentMessage","id","q","phase","final_answer","delivery","async",
                        "questions",List.of(Map.of("title","需要发布吗？")));
                item("item/started",question);
                notify("item/agentMessage/delta", Map.of("threadId",THREAD,"turnId",TURN,"itemId","q","delta","需要发布吗？"));
                item("item/completed",question);
                item("item/completed",Map.of("id","f","type","userMessage","content",List.of(Map.of("type","text","text",
                        "<send_user_message_question_reply>[{\"answer\":\"仅本机\"}]</send_user_message_question_reply>"))));
                item("item/completed",Map.of("id","incoming","type","functionCallOutput","namespace","codex_app",
                        "name","send_message_to_thread","kind","delegation","output","追加核对","isSteer",true));
                item("item/completed",Map.of("id","outgoing","type","mcpToolCall","server","codex_app",
                        "tool","send_message_to_thread","status","completed","arguments",Map.of("prompt","已核对")));
                item("item/completed",Map.of("id","assistant","type","agentMessage","text","最终答复"));
                finish("completed");
            }
            case "journal" -> {
                String command = journalCommand(Path.of(cwd).getParent());
                approval(90, "item/commandExecution/requestApproval", Map.of("command", command, "cwd", cwd));
                decision(90, "decline");
                approval(91, "item/commandExecution/requestApproval", Map.of("command", command, "cwd", cwd));
                decision(91, "accept");
                approval(92, "item/commandExecution/requestApproval", Map.of("command", "echo \u001b[2J", "cwd", cwd));
                decision(92, "decline");
                finish("completed");
            }
            case "approval" -> {
                approval(77, "item/commandExecution/requestApproval", Map.of("command", "printf hello", "cwd", cwd));
                decision(77, "accept");
                item("item/started", Map.of("id", "patch", "type", "fileChange",
                        "changes", List.of(Map.of("path", "example.txt", "kind", Map.of("type", "add")))));
                approval("approval-string", "item/fileChange/requestApproval", Map.of("itemId", "patch"));
                decision("approval-string", "decline");
                approval(80, "item/commandExecution/requestApproval", Map.of(
                        "networkApprovalContext", Map.of("protocol", "https", "host", "example.com")));
                decision(80, "decline");
                item("item/started", Map.of("id", "outside", "type", "fileChange", "changes", List.of(
                        Map.of("path", Path.of(cwd).resolveSibling("outside.txt").toString(), "kind", Map.of("type", "update")))));
                approval(81, "item/fileChange/requestApproval", Map.of("itemId", "outside"));
                decision(81, "decline");
                item("item/started", Map.of("id", "move", "type", "fileChange", "changes", List.of(
                        Map.of("path", "example.txt", "kind", Map.of("type", "update", "move_path", "../outside.txt")))));
                approval(76, "item/fileChange/requestApproval", Map.of("itemId", "move"));
                decision(76, "decline");
                approval(78, "item/commandExecution/requestApproval",
                        Map.of("command", "printf outside", "cwd", Path.of(cwd).getParent().toString()));
                decision(78, "decline");
                approval(79, "item/dynamic-tool", Map.of());
                JsonNode unsupported = read();
                check(unsupported.path("id").asInt() == 79 && unsupported.path("error").path("code").asInt() == -32601);
                finish("completed");
            }
            case "interrupt", "race", "delivery-failure" -> {
                delta("working");
                interrupt(expect("turn/interrupt"), !prompt.equals("delivery-failure"));
                finish(prompt.equals("race") ? "completed" : "interrupted");
            }
            case "wait-for-approval" -> {
                approval(83, "item/commandExecution/requestApproval", Map.of("command", "printf pending", "cwd", cwd));
                decision(83, "accept");
                finish("completed");
            }
            default -> throw new IllegalArgumentException();
        }
    }

    private void interrupt(JsonNode request, boolean waitForRelease) throws Exception {
        check(request.path("method").asString().equals("turn/interrupt"));
        check(request.path("params").path("threadId").asString().equals(THREAD));
        check(request.path("params").path("turnId").asString().equals(TURN));
        Files.writeString(Path.of("interrupt-received"), "");
        reply(request, Map.of());
        if (waitForRelease) {
            while (!Files.isRegularFile(Path.of("release"))) Thread.sleep(20);
        }
    }

    static String journalCommand(Path directory) {
        return "python3 - <<'PY'\nfrom pathlib import Path\nwith Path('"
                + directory.resolve("踩坑日志.md") + "').open('a') as log:\n\tlog.write('"
                + "记录".repeat(1024) + "')\nPY";
    }

    private void decision(Object id, String expected) throws IOException {
        JsonNode reply = read();
        check(reply.path("id").equals(JSON.valueToTree(id)) && reply.path("result").path("decision").asString().equals(expected));
        notify("serverRequest/resolved", Map.of("threadId", THREAD, "requestId", id));
    }

    private void approval(Object id, String method, Map<String, ?> values) {
        var params = new java.util.HashMap<String, Object>(values);
        params.put("threadId", THREAD);
        params.put("turnId", TURN);
        send(Map.of("method", method, "id", id, "params", params));
    }

    private void delta(String text) {
        notify("item/agentMessage/delta", Map.of("threadId", THREAD, "turnId", TURN, "itemId", "assistant", "delta", text));
    }

    private void item(String method, Map<String, ?> item) {
        notify(method, Map.of("threadId", THREAD, "turnId", TURN, "item", item));
    }

    private void finish(String status) {
        notify("turn/completed", Map.of("threadId", THREAD, "turn", turn(status)));
    }

    private static Map<String, String> turn(String status) {
        return Map.of("id", TURN, "status", status);
    }

    private JsonNode expect(String method) throws IOException {
        JsonNode frame = read();
        check(frame != null && frame.path("method").asString().equals(method));
        return frame;
    }

    private JsonNode read() throws IOException {
        String line = input.readLine();
        return line == null ? null : JSON.readTree(line);
    }

    private void reply(JsonNode frame, Map<String, ?> values) {
        send(Map.of("id", frame.path("id"), "result", values));
    }

    private void notify(String method, Map<String, ?> params) {
        send(Map.of("method", method, "params", params));
    }

    private void send(Map<String, ?> frame) {
        output.println(JSON.writeValueAsString(frame));
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected fixture protocol");
    }
}
