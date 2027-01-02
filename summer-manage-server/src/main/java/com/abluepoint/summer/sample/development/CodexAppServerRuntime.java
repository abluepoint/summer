package com.abluepoint.summer.sample.development;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

import tools.jackson.databind.JsonNode;

/** Codex stdio adapter for one server-owned profile and session store. */
public final class CodexAppServerRuntime implements AgentRuntime {
    private static final int INITIALIZE = 1;
    private static final int READ_THREAD = 2;
    private static final int OPEN_THREAD = 3;
    private static final int START_TURN = 4;
    private static final int INTERRUPT_TURN = 5;
    private static final int UPLOAD_IMAGE = 6;
    // Encodes to 1 MiB, leaving room for the envelope on both remote transports.
    private static final int IMAGE_CHUNK_BYTES = 768 * 1024;
    private static final List<Integer> WRITER_RETRY_SECONDS = List.of(1, 2, 4, 8);
    private static final Duration CONTROL_GRACE = Duration.ofSeconds(3);
    private static final Duration APPROVAL_WINDOW = Duration.ofMinutes(2);
    private static final int MAX_TEXT = 256 * 1024;

    private final CodexModelCatalog catalog = new CodexModelCatalog();
    private final RuntimeRateLimits limits = new RuntimeRateLimits();
    private final Cache<UUID, CodexModelCatalog> remoteCatalogs = Caffeine.newBuilder().maximumSize(128).build();
    private final CodexPredictionConfig.Source predictionConfig;
    private final Cache<SourceTurn, Optional<String>> suggestions = Caffeine.newBuilder()
            .maximumSize(256).expireAfterWrite(Duration.ofMinutes(10)).build();
    private final String profileId;
    private final Path executable;
    private final Path workspaceRoot;
    private final List<Path> executionRoots;
    private final Path codexHome;
    private final boolean sharedAppServer;
    private final RemoteCodexChannel remote;
    private final Sandbox sandbox;
    private final Map<String, String> environment;
    static final class ActiveRuns {
        private final Map<UUID, Run> runs = new HashMap<>();
    }
    private final Map<UUID, Run> runs;

    static final class WorkspaceUnavailable extends IllegalArgumentException {
        WorkspaceUnavailable(String reason) { super(reason); }
    }

    static final class ExecutionBusy extends IllegalArgumentException {
        ExecutionBusy() { super("Run, session, or workspace already active"); }
    }

    public enum Sandbox {
        READ_ONLY("read-only"), WORKSPACE_WRITE("workspace-write");

        private final String wireValue;

        Sandbox(String wireValue) {
            this.wireValue = wireValue;
        }
    }

    public CodexAppServerRuntime(String profileId, Path executable, Path workspaceRoot, Path codexHome,
                                 Sandbox sandbox, Map<String, String> environment) throws IOException {
        this(profileId, executable, workspaceRoot, codexHome, sandbox, environment, List.of(), new ActiveRuns());
    }

    CodexAppServerRuntime(String profileId, Path executable, Path workspaceRoot, Path codexHome,
                          Sandbox sandbox, Map<String, String> environment, List<Path> executionRoots, ActiveRuns active) throws IOException {
        this(profileId, executable, workspaceRoot, codexHome, sandbox, environment, executionRoots, active, CodexPredictionConfig::read);
    }

    CodexAppServerRuntime(String profileId, Path executable, Path workspaceRoot, Path codexHome,
                          Sandbox sandbox, Map<String, String> environment, List<Path> executionRoots, ActiveRuns active,
                          CodexPredictionConfig.Source predictionConfig) throws IOException {
        this(profileId, executable, workspaceRoot, codexHome, sandbox, environment, executionRoots, active,
                predictionConfig, false);
    }

    CodexAppServerRuntime(String profileId, Path executable, Path workspaceRoot, Path codexHome,
                          Sandbox sandbox, Map<String, String> environment, List<Path> executionRoots, ActiveRuns active,
                          CodexPredictionConfig.Source predictionConfig, boolean sharedAppServer) throws IOException {
        this.predictionConfig = predictionConfig;
        this.remote = null;
        this.sharedAppServer = sharedAppServer;
        this.runs = active.runs;
        this.executionRoots = List.copyOf(executionRoots);
        this.profileId = Objects.requireNonNull(profileId);
        this.executable = executable.toRealPath();
        this.workspaceRoot = directory(workspaceRoot);
        this.codexHome = directory(codexHome);
        this.sandbox = Objects.requireNonNull(sandbox);
        this.environment = Map.copyOf(environment);
        if (profileId.isBlank() || overlaps(this.workspaceRoot, this.codexHome)
                || this.executable.startsWith(this.workspaceRoot)
                || executionRoots.stream().anyMatch(root -> overlaps(root, this.codexHome) || this.executable.startsWith(root))) {
            throw new IllegalArgumentException("Invalid Codex runtime profile");
        }
    }

    CodexAppServerRuntime(Path workspace, List<Path> roots, Sandbox sandbox, RemoteCodexChannel remote) {
        this.profileId = "web";
        this.executable = null;
        this.workspaceRoot = workspace;
        this.codexHome = null;
        this.sandbox = sandbox;
        this.environment = Map.of();
        this.executionRoots = List.copyOf(roots);
        this.runs = new ActiveRuns().runs;
        this.remote = remote;
        this.sharedAppServer = false;
        this.predictionConfig = ignored -> Optional.empty();
    }

    boolean remote() { return remote != null; }

    boolean available() { return !remote() || remote.modelConnection().online(); }

    boolean desktopAvailable() {
        if (!remote()) return true;
        var primary = remote.forExecution(null);
        return primary.provider().capabilities().desktopHistory() && primary.online();
    }

    @Override
    public CompletionStage<RunResult> execute(RunRequest request, Consumer<RunEvent> events, Target target) {
        var project = target.project();
        return execute(request, events, target.runtimeId(), target.maxConcurrency(), project == null ? null
                : new CodexDesktopHistory.Source(project.id(), project.name(), project.roots()));
    }

    UUID primaryRuntimeId() { return UUID.fromString(remote.runtimeId()); }

    CodexDesktopHistory desktopHistory(UUID runtimeId) {
        var channel = remote.forExecution(runtimeId);
        return new CodexDesktopHistory(channel.workspace(), channel::open);
    }

    List<ExecutionProjects.Project> remoteProjects(List<CodexDesktopHistory.Source> sources) {
        return remote.projects(sources);
    }

    boolean includesProject(ExecutionProjects.Project project) {
        return remote() && primaryRuntimeId().equals(project.runtimeId())
                && remote.includesProject(project.codexProjectId(), Path.of(project.localDirectory()));
    }

    private ProcessBuilder processBuilder(Path workspace) {
        var builder = new ProcessBuilder(executable.toString(), "app-server", "--listen", "stdio://")
                .directory(workspace.toFile());
        builder.environment().clear();
        builder.environment().putAll(environment);
        builder.environment().put("HOME", codexHome.toString());
        builder.environment().put("CODEX_HOME", codexHome.toString());
        return builder;
    }

    private CodexConnection.Open open(Path workspace) {
        return open(workspace, null);
    }

    private CodexConnection.Open open(Path workspace, UUID connectionId) {
        if (remote()) return (receive, fault) -> remote.forExecution(connectionId).open(receive, fault);
        return sharedAppServer
                ? (receive, fault) -> new CodexSocket(codexHome, receive, fault)
                : (receive, fault) -> new CodexStdio(processBuilder(workspace), receive, fault);
    }

    CodexDesktopHistory desktopHistory() {
        if (remote()) return new CodexDesktopHistory(workspaceRoot, null, open(workspaceRoot), null, remote::includesProject);
        return new CodexDesktopHistory(workspaceRoot, codexHome, open(workspaceRoot));
    }

    ModelCatalog models(UUID runtimeId) {
        var channel = remote.forExecution(runtimeId);
        return remoteCatalogs.get(runtimeId, ignored -> new CodexModelCatalog()).read(channel::open, channel.modelSession());
    }

    @Override
    public ModelCatalog models() {
        if (remote()) return catalog.read(remote.modelConnection()::open);
        return catalog.read(open(workspaceRoot));
    }

    @Override public RateLimits rateLimits(UUID runtimeId) throws IOException {
        if (!remote()) return limits.read(open(workspaceRoot), provider(), null);
        var channel = remote.forExecution(runtimeId);
        if (channel.provider() != provider()) throw new IOException("Runtime changed");
        return channel.rateLimits();
    }

    @Override
    public Optional<String> suggestNextMessage(SourceTurn source) {
        return suggestions.get(source, this::sampleNextMessage);
    }

    private Optional<String> sampleNextMessage(SourceTurn source) {
        String thread = source.session().id();
        try (var rpc = remote()
                ? CodexQueries.connectorQuery(open(workspaceRoot, source.runtimeId()), Duration.ofSeconds(45))
                : new CodexQueries(open(workspaceRoot), Duration.ofSeconds(45), true)) {
            if (remote()) {
                var result = rpc.call("summer/suggest", Map.of("threadId", thread, "expectedTurnId", source.turnId()));
                return source.turnId().equals(result.path("sourceTurnId").asString(null))
                        ? CodexPredictionConfig.suggestion(result.path("text").asString("")) : Optional.empty();
            }
            var settings = predictionConfig.read(rpc);
            if (settings.isEmpty()) return Optional.empty();
            var config = settings.get();
            var resumed = rpc.call("thread/resume", Map.of("threadId", thread, "excludeTurns", true));
            if (!thread.equals(resumed.path("thread").path("id").asString(null))
                    || config.unsupportedModels().contains(resumed.path("model").asString(""))) return Optional.empty();
            var params = new HashMap<String, Object>(Map.of("threadId", thread, "expectedTurnId", source.turnId(),
                    "threadSource", "composer_predictions", "turnTrigger", "composer_predictions", "disableMcp", true,
                    "prompt", config.prompt()));
            if (!config.effort().isEmpty()) params.put("effort", config.effort());
            var sample = rpc.call("thread/sample", params);
            if (source.turnId().equals(sample.path("sourceTurnId").asString(null)))
                return CodexPredictionConfig.suggestion(sample.path("text").asString(""));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | IllegalArgumentException unavailable) {
            // Suggestions are optional, including on App Server versions without thread/sample.
        }
        return Optional.empty();
    }

    @Override
    public Provider provider() {
        return Provider.CODEX_APP_SERVER;
    }

    @Override
    public CompletionStage<RunResult> execute(RunRequest request, Consumer<RunEvent> onEvent) {
        return execute(request, onEvent, null, 1);
    }

    int currentConcurrency(UUID connectionId, Path workspace) {
        synchronized (runs) {
            return (int) runs.values().stream().filter(run -> connectionId == null
                    ? overlaps(workspace, run.workspace) : connectionId.equals(run.connectionId)).count();
        }
    }

    CompletionStage<RunResult> execute(RunRequest request, Consumer<RunEvent> onEvent,
                                          UUID connectionId, int maxConcurrency) {
        return execute(request, onEvent, connectionId, maxConcurrency, null);
    }

    CompletionStage<RunResult> execute(RunRequest request, Consumer<RunEvent> onEvent, UUID connectionId,
                                       int maxConcurrency, CodexDesktopHistory.Source desktopProject) {
        var run = new Run(request, validate(request, desktopProject, connectionId), Objects.requireNonNull(onEvent), connectionId);
        synchronized (runs) {
            if (connectionId != null && currentConcurrency(connectionId, run.workspace) >= maxConcurrency) {
                throw new RejectedExecutionException("Runtime concurrency limit reached");
            }
            if (runs.containsKey(request.runId()) || runs.values().stream().anyMatch(run::conflictsWith)) {
                throw new ExecutionBusy();
            }
            runs.put(request.runId(), run);
        }
        Thread.startVirtualThread(run::execute);
        return run.completion.minimalCompletionStage();
    }

    @Override
    public CompletionStage<ControlReceipt> interrupt(UUID runId) {
        return control(runId, new Control(null, null, new CompletableFuture<>()));
    }

    @Override
    public CompletionStage<ControlReceipt> respond(UUID runId, UUID interactionId, Reply reply) {
        return control(runId, new Control(Objects.requireNonNull(interactionId),
                Objects.requireNonNull(reply), new CompletableFuture<>()));
    }

    private CompletionStage<ControlReceipt> control(UUID runId, Control control) {
        synchronized (runs) {
            Run run = runs.get(Objects.requireNonNull(runId));
            if (run == null || !run.acceptingControls) {
                return CompletableFuture.completedStage(ControlReceipt.INACTIVE);
            }
            if (!run.inbox.offer(control)) {
                return CompletableFuture.failedStage(new RejectedExecutionException("Codex control queue is full"));
            }
        }
        return control.receipt().thenApplyAsync(Function.identity());
    }

    private Path validate(RunRequest request, CodexDesktopHistory.Source desktopProject, UUID connectionId) {
        Objects.requireNonNull(request.runId());
        if (sandbox == Sandbox.READ_ONLY && request.permissionPolicy() != PermissionPolicy.ASK)
            throw new IllegalArgumentException("Read-only profile cannot change its permission policy");
        if (!profileId.equals(request.profileId()) || request.prompt().isBlank()
                || request.prompt().length() > MAX_TEXT || request.startupTimeout().isZero()
                || request.startupTimeout().isNegative() || request.startupTimeout().compareTo(Duration.ofDays(1)) > 0) {
            throw new IllegalArgumentException("Invalid Codex run request");
        }
        request.resumeSession().ifPresent(session -> {
            if (session.provider() != provider() || !session.id().matches("[A-Za-z0-9_-]{1,128}")) {
                throw new IllegalArgumentException("Invalid Codex session reference");
            }
        });
        if (remote()) {
            var channel = remote.forExecution(connectionId);
            Path workspace = request.workingDirectory();
            if (channel.provider() == provider() && remote.permitsWorkspace(channel, workspace, desktopProject)) return workspace;
            throw new WorkspaceUnavailable("Workspace is outside the remote Codex profile");
        }
        try {
            Path workspace = directory(request.workingDirectory());
            if (desktopProject != null) {
                if (workspace.equals(request.workingDirectory()) && desktopProject.roots().contains(workspace.toString())
                        && !overlaps(workspace, codexHome) && !executable.startsWith(workspace)
                        && Files.isReadable(workspace) && Files.isExecutable(workspace)) return workspace;
                throw new WorkspaceUnavailable("Mapped Codex project directory is unavailable");
            }
            if ((executionRoots.isEmpty() || workspace.equals(request.workingDirectory()))
                    && (workspace.startsWith(workspaceRoot) || executionRoots.stream().anyMatch(workspace::startsWith)))
                return workspace;
        } catch (IOException ignored) {
            // Expose the same error for missing and forbidden workspaces.
        }
        throw new WorkspaceUnavailable("Workspace is outside the Codex profile or unavailable");
    }

    private static Path directory(Path path) throws IOException {
        Path actual = path.toRealPath();
        if (!Files.isDirectory(actual)) throw new IOException("Runtime directory is unavailable");
        return actual;
    }

    private static boolean overlaps(Path first, Path second) {
        return first.startsWith(second) || second.startsWith(first);
    }

    private sealed interface Message permits Frame, Fault, Control, DeliveryFault {}
    private record Frame(JsonNode value) implements Message {}
    private record Fault(FailureCode code) implements Message {}
    private record Control(UUID interaction, Reply reply, CompletableFuture<ControlReceipt> receipt) implements Message {}
    private record DeliveryFault() implements Message {}

    private static final class Approval {
        private final UUID id = UUID.randomUUID();
        private final JsonNode rpcId;
        private final long deadline;
        private ApprovalDecision decision;
        private CompletableFuture<ControlReceipt> receipt;
        private InteractionEnd end;

        private Approval(JsonNode rpcId, long deadline) {
            this.rpcId = rpcId;
            this.deadline = deadline;
        }
    }

    private final class Run {
        private final RunRequest request;
        private final Path workspace;
        private final UUID connectionId;
        private final long startupDeadline;
        private final Consumer<RunEvent> sink;
        private final CompletableFuture<RunResult> completion = new CompletableFuture<>();
        private final ArrayBlockingQueue<Message> inbox = new ArrayBlockingQueue<>(32);
        private final ArrayBlockingQueue<RunEvent> events = new ArrayBlockingQueue<>(128);
        private final Set<Integer> pendingRequests = new HashSet<>();
        private final Map<UUID, Approval> approvals = new HashMap<>();
        private final Map<String, String> fileChangeSummaries = new HashMap<>();
        private volatile boolean deliveryFailed;
        private volatile boolean deliveryClosed;
        private boolean acceptingControls = true;
        private long sequence;
        private CodexConnection connection;
        private final List<JsonNode> pendingTurnFrames = new ArrayList<>();
        private String threadId;
        private String turnId;
        private int imageIndex;
        private long imageOffset;
        private long imageSize;
        private int writerRetries;
        private long retryResumeAt;
        private boolean submitted;
        private boolean stopping;
        private boolean timedOut;
        private boolean interruptSent;
        private long stopDeadline;
        private CompletableFuture<ControlReceipt> interruptReceipt;
        private final Set<String> nonAnswerIds = new HashSet<>();
        private boolean receivedInput;
        private String finalMessageId;
        private String finalText;
        private RunResult result;

        private Run(RunRequest request, Path workspace, Consumer<RunEvent> sink, UUID connectionId) {
            this.connectionId = connectionId;
            this.request = request;
            this.workspace = workspace;
            this.sink = sink;
            startupDeadline = System.nanoTime() + request.startupTimeout().toNanos();
        }

        private boolean conflictsWith(Run other) {
            boolean sharesConnection = connectionId != null && connectionId.equals(other.connectionId)
                    && workspace.equals(other.workspace);
            return (!sharesConnection && overlaps(workspace, other.workspace))
                    || request.resumeSession().filter(session -> other.request.resumeSession().filter(session::equals)
                            .isPresent()).isPresent();
        }

        private void execute() {
            Thread delivery = Thread.startVirtualThread(this::deliver);
            try (var stdio = open(workspace, connectionId).connect(value -> post(new Frame(value)),
                    code -> post(new Fault(code)))) {
                connection = stdio;
                request(INITIALIZE, "initialize", Map.of(
                        "capabilities", Map.of("experimentalApi", true, "requiredHumanApproval", true),
                        "clientInfo", Map.of("name", "summer_development", "version", "1.0.0")));
                while (result == null) {
                    checkDeadlines();
                    if (result != null) break;
                    long wait = waitNanos();
                    Message message = wait == Long.MAX_VALUE ? inbox.take() : inbox.poll(wait, TimeUnit.NANOSECONDS);
                    switch (message) {
                        case null -> { }
                        case Frame frame -> handle(frame.value());
                        case Fault fault -> fail(fault.code());
                        case Control control -> applyControl(control);
                        case DeliveryFault fault -> beginStop();
                    }
                }
            } catch (IOException startupFailure) {
                fail(FailureCode.START_FAILED);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                fail(FailureCode.CONNECTION_LOST);
            } catch (RuntimeException protocolFailure) {
                fail(FailureCode.PROTOCOL_ERROR);
            } finally {
                finish(delivery);
            }
        }

        private void post(Message message) {
            try {
                inbox.put(message);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        }

        private void deliver() {
            try {
                while (!deliveryClosed || !events.isEmpty()) {
                    RunEvent next = events.poll(50, TimeUnit.MILLISECONDS);
                    if (next != null) sink.accept(next);
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException | AssertionError rejected) {
                deliveryFailed = true;
                inbox.offer(new DeliveryFault());
            }
        }

        private void emit(Event event) {
            if (!deliveryFailed && !events.offer(new RunEvent(++sequence, Instant.now(), event))) {
                deliveryFailed = true;
            }
        }

        private void finish(Thread delivery) {
            synchronized (runs) {
                acceptingControls = false;
                Message pending;
                while ((pending = inbox.poll()) != null) {
                    if (pending instanceof Control control) control.receipt().complete(ControlReceipt.INACTIVE);
                }
            }
            if (interruptReceipt != null) {
                interruptReceipt.complete(interruptSent ? ControlReceipt.DELIVERY_UNKNOWN : ControlReceipt.INACTIVE);
            }
            approvals.values().forEach(approval -> {
                if (approval.receipt != null) approval.receipt.complete(ControlReceipt.DELIVERY_UNKNOWN);
                closeApproval(approval, InteractionEnd.WITHDRAWN);
            });
            deliveryClosed = true;
            try {
                if (!delivery.join(Duration.ofSeconds(remote() ? 5 : 1))) deliveryFailed = true;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                deliveryFailed = true;
            } finally {
                delivery.interrupt();
            }
            if (deliveryFailed) {
                RunStatus status = result.status() == RunStatus.UNKNOWN ? RunStatus.UNKNOWN : RunStatus.FAILED;
                result = failure(status, FailureCode.EVENT_DELIVERY_FAILED);
            }
            synchronized (runs) {
                runs.remove(request.runId(), this);
            }
            completion.complete(result);
        }

        private long waitNanos() {
            long now = System.nanoTime();
            long wait = Long.MAX_VALUE;
            if (stopping) wait = stopDeadline - now;
            else if (turnId == null) wait = startupDeadline - now;
            if (!stopping && retryResumeAt != 0) wait = Math.min(wait, retryResumeAt - now);
            for (Approval approval : approvals.values()) {
                if (approval.end == null && approval.decision == null) wait = Math.min(wait, approval.deadline - now);
            }
            return Math.max(0, wait);
        }

        private void checkDeadlines() {
            long now = System.nanoTime();
            if (!stopping && turnId == null && now - startupDeadline >= 0) {
                timedOut = true;
                beginStop();
            }
            if (deliveryFailed && !stopping) beginStop();
            if (result != null) return;
            if (!stopping && retryResumeAt != 0 && now - retryResumeAt >= 0) {
                retryResumeAt = 0;
                openThread();
            }
            if (stopping && now - stopDeadline >= 0) {
                fail(FailureCode.CONNECTION_LOST);
                return;
            }
            for (Approval approval : approvals.values()) {
                if (approval.end == null && approval.decision == null && now - approval.deadline >= 0) {
                    send(Map.of("id", approval.rpcId, "result", Map.of("decision", "decline")), null);
                    closeApproval(approval, InteractionEnd.EXPIRED);
                }
            }
        }

        private void handle(JsonNode frame) {
            JsonNode id = frame.path("id");
            if (frame.has("method")) {
                String method = text(frame, "method");
                if (sharedAppServer && submitted && turnId == null
                        && threadId.equals(frame.path("params").path("threadId").asString())) {
                    if (pendingTurnFrames.size() == 256) fail(FailureCode.PROTOCOL_ERROR);
                    else pendingTurnFrames.add(frame);
                    return;
                }
                if (id.isMissingNode()) notification(method, frame.path("params"));
                else serverRequest(id, method, frame.path("params"));
            } else if (id.isInt() && frame.has("result") != frame.has("error")) {
                response(id.intValue(), frame);
            } else {
                fail(FailureCode.PROTOCOL_ERROR);
            }
        }

        private void response(int id, JsonNode frame) {
            if (!pendingRequests.remove(id)) {
                fail(FailureCode.PROTOCOL_ERROR);
                return;
            }
            if (frame.has("error")) {
                if (id == UPLOAD_IMAGE) {
                    fail(FailureCode.IMAGE_UPLOAD_FAILED);
                    return;
                }
                if (id == INTERRUPT_TURN && interruptReceipt != null) {
                    interruptReceipt.complete(ControlReceipt.INACTIVE);
                    return;
                }
                JsonNode error = frame.path("error");
                if (id == OPEN_THREAD && error.path("code").isInt() && error.path("code").intValue() == -32000
                        && "Operation outside the approved Codex runtime".equals(error.path("message").asString(""))) {
                    fail(FailureCode.THREAD_OPEN_REJECTED);
                    return;
                }
                if (id == OPEN_THREAD && request.resumeSession().isPresent()
                        && error.path("code").asInt(0) == -32600
                        && ("thread " + request.resumeSession().orElseThrow().id() + " already has an active writer")
                                .equals(error.path("message").asString(""))) {
                    if (writerRetries == WRITER_RETRY_SECONDS.size()) {
                        writerStep(StepState.FAILED);
                        fail(FailureCode.SESSION_BUSY);
                    } else {
                        if (writerRetries == 0) writerStep(StepState.RUNNING);
                        int delay = WRITER_RETRY_SECONDS.get(writerRetries++);
                        retryResumeAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(delay);
                    }
                    return;
                }
                if (id == READ_THREAD || id == OPEN_THREAD && request.resumeSession().isPresent()) {
                    result = failure(RunStatus.FAILED, FailureCode.SESSION_UNAVAILABLE);
                } else {
                    result = failure(RunStatus.FAILED, FailureCode.RUNTIME_ERROR);
                }
                return;
            }
            JsonNode value = frame.path("result");
            switch (id) {
                case INITIALIZE -> {
                    send(Map.of("method", "initialized"), null);
                    if (request.resumeSession().isPresent()) {
                        request(READ_THREAD, "thread/read", Map.of("threadId", request.resumeSession().orElseThrow().id()));
                    } else {
                        openThread();
                    }
                }
                case READ_THREAD -> {
                    JsonNode thread = value.path("thread");
                    if (!request.resumeSession().orElseThrow().id().equals(text(thread, "id")) || !sameWorkspace(thread)) {
                        result = failure(RunStatus.FAILED, FailureCode.SESSION_UNAVAILABLE);
                    } else if (sharedAppServer && active(thread)) {
                        fail(FailureCode.SESSION_BUSY);
                    } else {
                        openThread();
                    }
                }
                case OPEN_THREAD -> {
                    if ((!sharedAppServer || request.resumeSession().isEmpty()) && !matchesPolicy(value)) {
                        result = new RunResult(RunStatus.FAILED, Optional.empty(), Optional.of(new Failure(
                                FailureCode.PROTOCOL_ERROR, "Codex 返回的执行权限与会话设置不一致，本条消息未执行。请检查工作目录和审批设置。")));
                        return;
                    }
                    JsonNode thread = value.path("thread");
                    if (!sameWorkspace(thread) || request.resumeSession().filter(
                            session -> !session.id().equals(text(thread, "id"))).isPresent()) {
                        result = failure(RunStatus.FAILED, FailureCode.SESSION_UNAVAILABLE);
                        return;
                    }
                    if (sharedAppServer && active(thread)) {
                        fail(FailureCode.SESSION_BUSY);
                        return;
                    }
                    if (writerRetries > 0) writerStep(StepState.SUCCEEDED);
                    threadId = text(thread, "id");
                    emit(new SessionBound(new SessionRef(provider(), threadId)));
                    prepareTurn();
                }
                case UPLOAD_IMAGE -> {
                    if (value.path("index").asInt(-1) != imageIndex || value.path("offset").asLong(-1) != imageOffset) {
                        fail(FailureCode.IMAGE_UPLOAD_FAILED);
                        return;
                    }
                    if (imageOffset == imageSize) {
                        imageIndex++;
                        imageOffset = 0;
                    }
                    prepareTurn();
                }
                case START_TURN -> {
                    bindTurn(text(value.path("turn"), "id"));
                    if (stopping) sendInterrupt();
                    for (JsonNode pending : pendingTurnFrames) {
                        if (result != null) break;
                        handle(pending);
                    }
                    pendingTurnFrames.clear();
                }
                case INTERRUPT_TURN -> {
                    if (interruptReceipt != null) interruptReceipt.complete(ControlReceipt.ACCEPTED);
                }
                default -> fail(FailureCode.PROTOCOL_ERROR);
            }
        }

        private void prepareTurn() {
            checkDeadlines();
            if (result != null) return;
            // Keep at most one chunk outstanding. A stop or a failed upload must never start a text-only turn.
            if (remote() && imageIndex < request.images().size()) {
                try (var file = Files.newByteChannel(request.images().get(imageIndex))) {
                    if (imageOffset == 0) imageSize = file.size();
                    file.position(imageOffset);
                    byte[] chunk = Channels.newInputStream(file).readNBytes(IMAGE_CHUNK_BYTES);
                    if (chunk.length == 0 || imageOffset + chunk.length > imageSize) {
                        fail(FailureCode.IMAGE_UPLOAD_FAILED);
                        return;
                    }
                    request(UPLOAD_IMAGE, "summer/image/upload", Map.of("threadId", threadId, "index", imageIndex,
                            "offset", imageOffset, "size", imageSize, "chunk", Base64.getEncoder().encodeToString(chunk)));
                    imageOffset += chunk.length;
                } catch (IOException unavailable) {
                    fail(FailureCode.IMAGE_UPLOAD_FAILED);
                }
                return;
            }
            var parameters = new HashMap<String, Object>();
            parameters.put("threadId", threadId);
            var input = new ArrayList<Map<String, ?>>();
            input.add(Map.of("type", "text", "text", request.prompt(), "text_elements", List.of()));
            if (remote()) {
                if (imageIndex > 0) parameters.put("summerImageCount", imageIndex);
            } else {
                for (Path path : request.images()) input.add(Map.of("type", "localImage", "path", path.toString()));
            }
            parameters.put("input", input);
            if (request.model() != null) parameters.put("model", request.model());
            if (request.effort() != null) parameters.put("effort", request.effort());
            if (request.serviceTier() != null) parameters.put("serviceTierForTurn", request.serviceTier());
            if (sharedAppServer || remote()) {
                // A resume of an already loaded thread retains the other client's settings.
                parameters.put("cwd", workspace.toString());
                if (request.resumeSession().isPresent() && !fullAccess() && sandbox == Sandbox.WORKSPACE_WRITE) {
                    parameters.put("runtimeWorkspaceRoots", List.of(workspace.toString()));
                }
                parameters.put("approvalPolicy", fullAccess() ? "never" : "on-request");
                parameters.put("approvalsReviewer", reviewer());
                parameters.put("sandboxPolicy", turnSandbox());
            }
            submitted = true;
            request(START_TURN, "turn/start", parameters);
        }

        private boolean fullAccess() {
            return request.permissionPolicy() == PermissionPolicy.FULL_ACCESS;
        }

        private String reviewer() {
            return request.permissionPolicy() == PermissionPolicy.AUTO_REVIEW ? "auto_review" : "user";
        }

        private Map<String, ?> turnSandbox() {
            if (fullAccess()) return Map.of("type", "dangerFullAccess");
            if (sandbox == Sandbox.READ_ONLY) return Map.of("type", "readOnly");
            return Map.of("type", "workspaceWrite", "writableRoots", List.of(workspace.toString()),
                    "networkAccess", false, "excludeTmpdirEnvVar", true, "excludeSlashTmp", true);
        }

        private boolean active(JsonNode thread) {
            return "active".equals(thread.path("status").path("type").asString());
        }

        private void writerStep(StepState state) {
            emit(new StepChanged("resume-" + request.runId(), "runtime", "等待会话写入权", state));
        }

        private void openThread() {
            var parameters = new HashMap<String, Object>();
            parameters.put("cwd", workspace.toString());
            if (request.model() != null) parameters.put("model", request.model());
            parameters.put("approvalPolicy", fullAccess() ? "never" : "on-request");
            parameters.put("approvalsReviewer", reviewer());
            parameters.put("sandbox", fullAccess() ? "danger-full-access" : sandbox.wireValue);
            if (fullAccess()) {
                parameters.put("developerInstructions", "使用本轮生效的完全访问策略执行操作。追加踩坑日志时遵循工作区的锁和回读约定。");
            } else if (sandbox == Sandbox.WORKSPACE_WRITE) {
                // Setting cwd alone leaves saved desktop roots (e.g. visualizations) writable on resume.
                if (request.resumeSession().isPresent()) {
                    parameters.put("runtimeWorkspaceRoots", List.of(workspace.toString()));
                }
                parameters.put("developerInstructions", "需要追加工作区外的踩坑日志时，遵循工作区的锁和回读约定。"
                        + "在当前工作目录使用 exec_command，传入日志绝对路径、require_escalated 和说明写入目的的 justification，"
                        + "按当前策略请求此次授权。省略 prefix_rule。若被拒绝，结束本次写入。");
                parameters.put("config", Map.of("sandbox_workspace_write", Map.of(
                        "network_access", false, "exclude_tmpdir_env_var", true, "exclude_slash_tmp", true)));
            }
            if (request.resumeSession().isPresent()) {
                parameters.put("threadId", request.resumeSession().orElseThrow().id());
                parameters.put("excludeTurns", true);
                request(OPEN_THREAD, "thread/resume", parameters);
            } else {
                parameters.put("ephemeral", false);
                request(OPEN_THREAD, "thread/start", parameters);
            }
        }

        private boolean matchesPolicy(JsonNode response) {
            JsonNode effective = response.path("sandbox");
            if (!reviewer().equals(response.path("approvalsReviewer").asString())) return false;
            if (fullAccess()) return "never".equals(response.path("approvalPolicy").asString())
                    && "dangerFullAccess".equals(effective.path("type").asString());
            if (!"on-request".equals(response.path("approvalPolicy").asString())
                    || effective.path("networkAccess").asBoolean(true)) return false;
            if (sandbox == Sandbox.READ_ONLY) return "readOnly".equals(effective.path("type").asString());
            if (!"workspaceWrite".equals(effective.path("type").asString())
                    || !effective.path("excludeTmpdirEnvVar").asBoolean()
                    || !effective.path("excludeSlashTmp").asBoolean()
                    || !effective.path("writableRoots").isArray()) return false;
            for (JsonNode root : effective.path("writableRoots")) {
                if (!root.isString() || !insideWorkspace(root.asString())) return false;
            }
            return true;
        }

        private boolean sameWorkspace(JsonNode thread) {
            String reportedDirectory = text(thread, "cwd");
            if (remote()) return workspace.toString().equals(reportedDirectory);
            try {
                return workspace.equals(directory(Path.of(reportedDirectory)));
            } catch (IOException unavailable) {
                return false;
            }
        }

        private void bindTurn(String id) {
            if (turnId == null) turnId = id;
            if (!turnId.equals(id)) throw new IllegalArgumentException("Mismatched Codex turn");
        }

        private void notification(String method, JsonNode params) {
            if (!submitted || !threadId.equals(params.path("threadId").asString())) return;
            switch (method) {
                case "turn/started" -> {
                    if (sharedAppServer && !turnId.equals(params.path("turn").path("id").asString())) return;
                    bindTurn(text(params.path("turn"), "id"));
                    if (stopping) sendInterrupt();
                }
                case "thread/tokenUsage/updated" -> {
                    if (!matchesTurn(params)) return;
                    var usage = params.path("tokenUsage");
                    long used = usage.path("last").path("totalTokens").asLong(-1);
                    long window = usage.path("modelContextWindow").asLong(0);
                    if (used >= 0 && window > 0) emit(new ContextUsage(used, window));
                }
                case "turn/completed" -> {
                    JsonNode turn = params.path("turn");
                    if (sharedAppServer && !turnId.equals(turn.path("id").asString())) return;
                    bindTurn(text(turn, "id"));
                    for (JsonNode item : turn.path("items")) captureFinalText(item);
                    result = switch (text(turn, "status")) {
                        case "completed" -> terminal(RunStatus.SUCCEEDED);
                        case "failed" -> failure(RunStatus.FAILED, turnFailure(turn.path("error")));
                        case "interrupted" -> {
                            if (interruptReceipt != null && interruptSent) {
                                interruptReceipt.complete(ControlReceipt.ACCEPTED);
                            }
                            yield terminal(timedOut ? RunStatus.TIMED_OUT : RunStatus.INTERRUPTED);
                        }
                        default -> failure(RunStatus.UNKNOWN, FailureCode.PROTOCOL_ERROR);
                    };
                }
                case "item/agentMessage/delta" -> {
                    if (matchesTurn(params) && !nonAnswerIds.contains(text(params, "itemId")))
                        emit(new TextDelta(text(params, "itemId"), text(params, "delta")));
                }
                case "item/started", "item/completed" -> {
                    if (matchesTurn(params)) item(params.path("item"), method.equals("item/started"));
                }
                case "serverRequest/resolved" -> approvals.values().stream()
                        .filter(approval -> approval.rpcId.equals(params.path("requestId")))
                        .findFirst().ifPresent(approval -> closeApproval(approval,
                                approval.receipt != null && approval.receipt.getNow(null) == ControlReceipt.ACCEPTED
                                        ? InteractionEnd.ANSWERED : InteractionEnd.WITHDRAWN));
                default -> { }
            }
        }

        private boolean matchesTurn(JsonNode params) {
            return turnId != null && turnId.equals(params.path("turnId").asString());
        }

        private void item(JsonNode item, boolean started) {
            String type = text(item, "type");
            if (!started) captureFinalText(item);
            if (type.equals("agentMessage") && (CodexSteps.commentary(item) || CodexMessages.inline(item)
                    || !CodexMessages.visible(item))) {
                if (started) nonAnswerIds.add(text(item, "id"));
                else nonAnswerIds.remove(text(item, "id"));
            }
            if (!started && type.equals("userMessage")) {
                boolean echo = !receivedInput && CodexMessages.userText(item)
                        .equals(CodexDesktopPrompt.parse(request.prompt()).text().strip());
                receivedInput = true;
                if (echo) return;
            }
            if (type.equals("fileChange")) {
                String id = text(item, "id");
                if (started && fileChangeSummaries.size() < 32) {
                    fileSummary(item.path("changes")).ifPresent(summary -> fileChangeSummaries.put(id, summary));
                } else if (!started) {
                    fileChangeSummaries.remove(id);
                }
            }
            var step = CodexSteps.from(item, started);
            if (step != null && CodexMessages.conversation(step)) moveAnswerToSteps();
            if (step != null) emit(step);
        }

        private void moveAnswerToSteps() {
            var earlier = CodexMessages.earlierAnswer(finalMessageId, finalText);
            if (earlier == null) return;
            // A subsequent turn/completed frame can repeat the same item.
            nonAnswerIds.add(finalMessageId);
            finalMessageId = null;
            finalText = null;
            emit(earlier);
        }

        private void captureFinalText(JsonNode item) {
            if (CodexMessages.finalAnswer(item) && item.path("text").isString()) {
                String value = item.path("text").asString();
                String id = item.path("id").asString("");
                if (value.isBlank() || nonAnswerIds.contains(id)) return;
                if (!id.equals(finalMessageId)) moveAnswerToSteps();
                finalMessageId = id;
                finalText = value.length() <= MAX_TEXT ? value : value.substring(0, MAX_TEXT);
            }
        }

        private void serverRequest(JsonNode id, String method, JsonNode params) {
            if (sharedAppServer && params.has("threadId") && (!submitted
                    || !threadId.equals(params.path("threadId").asString()) || !matchesTurn(params))) return;
            if (!id.isIntegralNumber() && !id.isString()) {
                fail(FailureCode.PROTOCOL_ERROR);
                return;
            }
            String action = switch (method) {
                case "item/commandExecution/requestApproval" -> params.hasNonNull("networkApprovalContext")
                        ? "NETWORK_ACCESS" : "COMMAND_EXECUTION";
                case "item/fileChange/requestApproval" -> "FILE_CHANGE";
                default -> null;
            };
            if (action == null) {
                send(Map.of("id", id, "error", Map.of("code", -32601, "message", "Unsupported server request")), null);
                return;
            }
            if (approvals.values().stream().anyMatch(approval -> approval.rpcId.equals(id))) return;
            if (turnId == null && submitted && threadId.equals(params.path("threadId").asString())) {
                bindTurn(text(params, "turnId"));
                if (stopping) sendInterrupt();
            }
            String summary = null;
            if (sandbox == Sandbox.WORKSPACE_WRITE && !stopping && submitted
                    && threadId.equals(params.path("threadId").asString())
                    && matchesTurn(params) && approvals.size() < 128) {
                summary = switch (action) {
                    case "NETWORK_ACCESS" -> networkSummary(params.path("networkApprovalContext"));
                    case "COMMAND_EXECUTION" -> commandSummary(params);
                    default -> params.hasNonNull("grantRoot") ? null : fileChangeSummaries.get(params.path("itemId").asString());
                };
            }
            if (summary == null) {
                send(Map.of("id", id, "result", Map.of("decision", "decline")), null);
                return;
            }
            long expires = System.nanoTime() + APPROVAL_WINDOW.toNanos();
            var approval = new Approval(id, expires);
            approvals.put(approval.id, approval);
            emit(new InteractionRequested(approval.id, Instant.now().plusNanos(
                    Math.max(0, expires - System.nanoTime())), new ApprovalRequest(action, summary)));
        }

        private String commandSummary(JsonNode params) {
            String command = params.path("command").asString();
            String cwd = params.path("cwd").asString();
            if (command.isBlank() || command.length() > 16 * 1024
                    || command.codePoints().anyMatch(c -> c != '\n' && c != '\t' && Character.isISOControl(c))
                    || !cwd.isEmpty() && !insideWorkspace(cwd)) return null;
            return params.hasNonNull("additionalPermissions")
                    ? command + "\n附加权限 " + params.get("additionalPermissions") : command;
        }

        private String networkSummary(JsonNode context) {
            String host = context.path("host").asString("");
            String protocol = context.path("protocol").asString("");
            if (host.isBlank() || host.length() > 512 || host.codePoints().anyMatch(Character::isISOControl)
                    || !Set.of("http", "https", "socks5Tcp", "socks5Udp").contains(protocol)) return null;
            return protocol + " · " + host;
        }

        private Optional<String> fileSummary(JsonNode changes) {
            if (!changes.isArray() || changes.isEmpty() || changes.size() > 16) return Optional.empty();
            var summary = new StringBuilder();
            for (JsonNode change : changes) {
                String path = change.path("path").asString();
                String operation = change.path("kind").path("type").asString();
                String destination = change.path("kind").path("move_path").asString();
                if (!reviewablePath(path) || !Set.of("add", "update", "delete").contains(operation)
                        || !destination.isEmpty() && (!operation.equals("update") || !reviewablePath(destination))) {
                    return Optional.empty();
                }
                if (!summary.isEmpty()) summary.append(", ");
                summary.append(operation).append(' ').append(displayPath(path));
                if (!destination.isEmpty()) summary.append(" → ").append(displayPath(destination));
            }
            return Optional.of(summary.toString());
        }

        private boolean reviewablePath(String path) {
            if (path.isBlank() || path.length() > 512 || path.codePoints().anyMatch(Character::isISOControl)) return false;
            if (insideWorkspace(path)) return true;
            Path external = Path.of(path);
            return external.isAbsolute() && external.equals(external.normalize()) && !external.startsWith(workspace);
        }

        private Path displayPath(String path) {
            Path target = workspace.resolve(path).normalize();
            return target.startsWith(workspace) ? workspace.relativize(target) : target;
        }

        private boolean insideWorkspace(String value) {
            try {
                Path relativeOrAbsolute = Path.of(value);
                for (Path part : relativeOrAbsolute) {
                    if (part.toString().equals("..")) return false;
                }
                Path candidate = workspace.resolve(relativeOrAbsolute).normalize();
                if (!candidate.startsWith(workspace)) return false;
                // The connector and the remote sandbox resolve symlinks on the execution host.
                if (remote()) return true;
                while (candidate != null) {
                    if (Files.exists(candidate, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        return candidate.toRealPath().startsWith(workspace);
                    }
                    candidate = candidate.getParent();
                }
            } catch (IOException | IllegalArgumentException unavailable) {
                return false;
            }
            return false;
        }

        private void applyControl(Control control) {
            if (control.interaction() == null) {
                if (stopping) {
                    control.receipt().complete(ControlReceipt.ALREADY_APPLIED);
                } else {
                    interruptReceipt = control.receipt();
                    beginStop();
                }
                return;
            }
            Approval approval = approvals.get(control.interaction());
            if (approval == null) {
                control.receipt().complete(ControlReceipt.INACTIVE);
            } else if (approval.end == InteractionEnd.EXPIRED) {
                control.receipt().complete(ControlReceipt.EXPIRED);
            } else if (!(control.reply() instanceof ApprovalDecision decision)) {
                control.receipt().complete(ControlReceipt.INVALID_RESPONSE);
            } else if (approval.decision != null) {
                if (decision == approval.decision) {
                    approval.receipt.thenAccept(receipt -> control.receipt().complete(receipt == ControlReceipt.ACCEPTED
                            ? ControlReceipt.ALREADY_APPLIED : receipt));
                } else {
                    control.receipt().complete(ControlReceipt.CONFLICT);
                }
            } else if (approval.end != null || stopping) {
                control.receipt().complete(ControlReceipt.INACTIVE);
            } else {
                approval.decision = decision;
                approval.receipt = control.receipt();
                send(Map.of("id", approval.rpcId, "result", Map.of(
                        "decision", decision == ApprovalDecision.APPROVE_ONCE ? "accept" : "decline")), approval.receipt);
            }
        }

        private void closeApproval(Approval approval, InteractionEnd end) {
            if (approval.end == null) {
                approval.end = end;
                emit(new InteractionClosed(approval.id, end));
            }
        }

        private void beginStop() {
            if (stopping) return;
            stopping = true;
            stopDeadline = System.nanoTime() + CONTROL_GRACE.toNanos();
            if (!submitted) {
                if (interruptReceipt != null) interruptReceipt.complete(ControlReceipt.ACCEPTED);
                result = terminal(timedOut ? RunStatus.TIMED_OUT : RunStatus.INTERRUPTED);
            } else {
                sendInterrupt();
            }
        }

        private void sendInterrupt() {
            if (turnId != null && !interruptSent) {
                interruptSent = true;
                request(INTERRUPT_TURN, "turn/interrupt", Map.of("threadId", threadId, "turnId", turnId));
            }
        }

        private void request(int id, String method, Map<String, ?> parameters) {
            pendingRequests.add(id);
            send(Map.of("id", id, "method", method, "params", parameters), null);
        }

        private void send(Object message, CompletableFuture<ControlReceipt> receipt) {
            if (!connection.send(message, receipt)) fail(FailureCode.CONNECTION_LOST);
        }

        private void fail(FailureCode code) {
            if (result == null) result = failure(submitted ? RunStatus.UNKNOWN : RunStatus.FAILED, code);
        }

        private RunResult terminal(RunStatus status) {
            return new RunResult(status, Optional.ofNullable(finalText), Optional.empty(), turnId);
        }

        private RunResult failure(RunStatus status, FailureCode code) {
            return new RunResult(status, Optional.empty(), Optional.of(failureReason(code)), turnId);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isString()) throw new IllegalArgumentException("Invalid Codex message field");
        return value.asString();
    }

    static FailureCode turnFailure(JsonNode error) {
        JsonNode info = error.path("codexErrorInfo");
        if ("unauthorized".equals(info.asString(""))) return FailureCode.AUTHENTICATION_FAILED;
        for (JsonNode detail : info) {
            if (detail.path("httpStatusCode").asInt(0) == 401) return FailureCode.AUTHENTICATION_FAILED;
        }
        String message = error.path("message").asString("").toLowerCase(java.util.Locale.ROOT);
        if (message.contains("401 unauthorized") || message.contains("missing bearer"))
            return FailureCode.AUTHENTICATION_FAILED;
        return FailureCode.RUNTIME_ERROR;
    }

    static Failure failureReason(FailureCode code) {
        return new Failure(code, switch (code) {
            case START_FAILED -> "Codex 进程未能启动";
            case SESSION_BUSY -> "另一个 Codex 连接仍占用此会话，本条消息未执行。请在该连接释放会话后重新发送。";
            case SESSION_UNAVAILABLE -> "Codex 未能在当前工作目录恢复这个会话";
            case THREAD_OPEN_REJECTED -> "Summer Client 拒绝打开会话，本条消息未执行。请检查项目目录是否在授权范围内。"
                    + "若客户端未开启完全访问，请选择“请求批准”后在本会话重新发送。";
            case AUTHENTICATION_FAILED -> "Codex 认证失败，请在 Summer 执行环境中登录后重试。";
            case RUNTIME_ERROR -> "Codex 运行时报告本轮执行失败";
            case PROTOCOL_ERROR -> "Codex 返回了无法识别的执行消息";
            case CONNECTION_LOST -> "Codex 连接已关闭或无响应";
            case EVENT_DELIVERY_FAILED -> "未能接收完整的 Codex 执行事件";
            case IMAGE_UPLOAD_FAILED -> "图片未能传到远程运行时，本条指令未执行。请确认已更新运行时连接器后重试。";
        });
    }
}
