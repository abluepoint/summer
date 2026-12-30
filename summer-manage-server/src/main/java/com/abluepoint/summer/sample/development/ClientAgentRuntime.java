package com.abluepoint.summer.sample.development;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;

/** One authenticated Summer Client. Native protocol state stays on the execution host. */
final class ClientAgentRuntime implements AgentRuntime {
    private static final Duration APPROVAL_WINDOW = Duration.ofMinutes(2);
    private final RemoteCodexChannel channel;
    private final NativeModelCatalog catalog = new NativeModelCatalog();

    @Override public ModelCatalog models() { return catalog.read(channel); }
    @Override public RateLimits rateLimits(UUID runtimeId) throws IOException {
        if (!channel.runtimeId().equals(runtimeId.toString())) throw new IOException("Runtime changed");
        return channel.rateLimits();
    }

    private final ConcurrentMap<UUID, Run> active = new ConcurrentHashMap<>();

    ClientAgentRuntime(RemoteCodexChannel channel) { this.channel = channel; }

    @Override public Provider provider() { return channel.provider(); }

    JsonNode history(String sessionId) throws IOException {
        if (provider() != Provider.DEEPSEEK_HARNESS || !channel.online()) throw new IOException("History unavailable");
        try (var rpc = CodexQueries.connectorQuery(channel::open, Duration.ofSeconds(4))) {
            return rpc.call("summer/agent/history", sessionId == null ? Map.of() : Map.of("sessionId", sessionId));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
    }

    @Override public int concurrency() { return active.size(); }

    @Override public CompletionStage<RunResult> execute(RunRequest request, Consumer<RunEvent> sink) {
        return execute(request, sink, new Target(UUID.fromString(channel.runtimeId()), 1, false));
    }

    @Override public synchronized CompletionStage<RunResult> execute(RunRequest request, Consumer<RunEvent> sink, Target target) {
        if (target.project() != null || !channel.runtimeId().equals(target.runtimeId().toString()) || !channel.online()
                || !channel.permitsAgentDirectory(request.workingDirectory())
                || !"web".equals(request.profileId()) || request.prompt().isBlank() || request.prompt().length() > 262144
                || request.startupTimeout().isNegative() || request.startupTimeout().isZero()
                || request.startupTimeout().compareTo(Duration.ofDays(1)) > 0
                || request.permissionPolicy() != PermissionPolicy.ASK || !request.images().isEmpty()
                || request.serviceTier() != null || request.model() == null && request.effort() != null)
            throw new IllegalArgumentException("Invalid client agent request");
        if (request.model() != null && models().options().stream().noneMatch(o -> o.model().equals(request.model())
                && (request.effort() == null || o.efforts().contains(request.effort()))))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "所选模型或推理强度不可用，请刷新后重新选择");
        request.resumeSession().ifPresent(ref -> {
            if (ref.provider() != provider() || !validSession(ref.id())
                    || active.values().stream().anyMatch(run -> ref.equals(run.session)))
                throw new IllegalArgumentException("Invalid or busy session");
        });
        if (active.size() >= target.maxConcurrency()) throw new RejectedExecutionException();
        var run = new Run(request, sink, target.workspaceWrite());
        if (active.putIfAbsent(request.runId(), run) != null) throw new IllegalArgumentException("Duplicate run");
        return CompletableFuture.supplyAsync(() -> {
            try { return run.execute(); }
            finally { active.remove(request.runId(), run); }
        }, Thread::startVirtualThread);
    }

    static ContextUsage contextUsage(JsonNode usage) {
        var used = usage.path("usedTokens");
        var window = usage.path("windowTokens");
        if (!used.isIntegralNumber() || !window.isIntegralNumber()
                || !used.canConvertToLong() || !window.canConvertToLong()
                || used.asLong() < 0 || window.asLong() <= 0) return null;
        return new ContextUsage(used.asLong(), window.asLong());
    }

    private static boolean validSession(String id) {
        return id != null && id.matches("[a-zA-Z0-9_-]{1,128}");
    }

    @Override public CompletionStage<ControlReceipt> interrupt(UUID runId) {
        var run = active.get(runId);
        return run == null ? CompletableFuture.completedStage(ControlReceipt.INACTIVE) : run.cancel();
    }

    @Override public CompletionStage<ControlReceipt> respond(UUID runId, UUID id, Reply reply) {
        var run = active.get(runId);
        return run == null ? CompletableFuture.completedStage(ControlReceipt.INACTIVE) : run.reply(id, reply);
    }

    private static final class Approval {
        final Instant expires = Instant.now().plus(APPROVAL_WINDOW);
        volatile ApprovalDecision decision;
    }

    private final class Run {
        private final RunRequest request;
        private final Consumer<RunEvent> sink;
        private final boolean writable;
        private final BlockingQueue<JsonNode> frames = new ArrayBlockingQueue<>(256);
        private final Map<UUID, Approval> approvals = new ConcurrentHashMap<>();
        private final StringBuilder text = new StringBuilder();
        private volatile SessionRef session;
        private volatile boolean lost;
        private volatile boolean stopping;
        private volatile CodexConnection link;
        private long sequence;
        private long stopDeadline;

        Run(RunRequest request, Consumer<RunEvent> sink, boolean writable) {
            this.request = request;
            this.sink = sink;
            this.writable = writable;
            session = request.resumeSession().orElse(null);
        }

        private RunResult failure(RunStatus status, FailureCode code) {
            String message = switch (code) {
                case START_FAILED -> "无法启动客户端，请检查可执行程序和工作目录";
                case SESSION_UNAVAILABLE -> "无法在原工作目录恢复会话";
                case AUTHENTICATION_FAILED -> "模型认证失败，请检查执行主机上 ACP 配置的模型和对应的 API 密钥";
                case CONNECTION_LOST -> "连接中断，执行结果未知";
                case PROTOCOL_ERROR -> "执行协议异常，无法确认结果";
                default -> "执行失败，请检查本机客户端的登录和模型配置";
            };
            return new RunResult(status, Optional.empty(), Optional.of(new Failure(code, provider().label() + " " + message)));
        }

        private void emit(Event event) { sink.accept(new RunEvent(++sequence, Instant.now(), event)); }

        private synchronized CompletionStage<ControlReceipt> cancel() {
            if (stopping) return CompletableFuture.completedStage(ControlReceipt.ALREADY_APPLIED);
            stopDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            stopping = true;
            if (link == null) return CompletableFuture.completedStage(ControlReceipt.ACCEPTED);
            return send(Map.of("method", "summer/agent/interrupt"));
        }

        private CompletionStage<ControlReceipt> send(Object message) {
            var ack = new CompletableFuture<ControlReceipt>();
            if (link == null || !link.send(message, ack)) ack.complete(ControlReceipt.DELIVERY_UNKNOWN);
            return ack;
        }

        private synchronized CompletionStage<ControlReceipt> reply(UUID id, Reply reply) {
            var pending = approvals.get(id);
            if (pending == null || stopping) return CompletableFuture.completedStage(ControlReceipt.INACTIVE);
            if (!(reply instanceof ApprovalDecision decision))
                return CompletableFuture.completedStage(ControlReceipt.INVALID_RESPONSE);
            if (pending.decision != null) return CompletableFuture.completedStage(
                    decision == pending.decision ? ControlReceipt.ALREADY_APPLIED : ControlReceipt.CONFLICT);
            boolean expired = !pending.expires.isAfter(Instant.now());
            pending.decision = expired ? ApprovalDecision.DENY : decision;
            var ack = send(Map.of("id", id, "result", Map.of("allow", pending.decision == ApprovalDecision.APPROVE_ONCE)));
            return expired ? CompletableFuture.completedStage(ControlReceipt.EXPIRED) : ack;
        }

        private RunResult execute() {
            boolean timedOut = false;
            long deadline = System.nanoTime() + request.startupTimeout().toNanos();
            try (var connection = channel.open(frame -> {
                if (!frames.offer(frame)) lost = true;
            }, ignored -> lost = true)) {
                var params = new HashMap<String, Object>(Map.of("provider", provider(), "cwd", request.workingDirectory().toString(),
                        "prompt", request.prompt(), "workspaceWrite", writable));
                if (session != null) params.put("sessionId", session.id());
                if (request.model() != null) params.put("model", request.model());
                if (request.effort() != null) params.put("effort", request.effort());
                synchronized (this) {
                    if (stopping) return new RunResult(RunStatus.INTERRUPTED, Optional.empty(), Optional.empty());
                    link = connection;
                    if (!link.send(Map.of("id", 1, "method", "summer/agent/run", "contextUsage", true, "params", params), null))
                        return failure(RunStatus.FAILED, FailureCode.START_FAILED);
                }
                while (!lost) {
                    if (!stopping && System.nanoTime() - deadline >= 0) {
                        timedOut = true;
                        cancel();
                    }
                    if (stopping && System.nanoTime() - stopDeadline >= 0) break;
                    if (!stopping) approvals.forEach((id, pending) -> {
                        if (pending.decision == null && !pending.expires.isAfter(Instant.now())) reply(id, ApprovalDecision.DENY);
                    });
                    var frame = frames.poll(250, TimeUnit.MILLISECONDS);
                    if (frame == null) continue;
                    if (!frame.has("method")) {
                        if (frame.path("id").asInt(-1) != 1) throw new IllegalArgumentException();
                        if (frame.has("error")) return failure(RunStatus.FAILED,
                                session == null ? FailureCode.START_FAILED : FailureCode.SESSION_UNAVAILABLE);
                        String status = frame.path("result").path("status").asString("");
                        return switch (status) {
                            case "SUCCEEDED" -> {
                                if (session == null) throw new IllegalArgumentException();
                                yield new RunResult(RunStatus.SUCCEEDED, Optional.of(text.toString()), Optional.empty());
                            }
                            case "INTERRUPTED" -> new RunResult(timedOut ? RunStatus.TIMED_OUT : RunStatus.INTERRUPTED,
                                    Optional.empty(), Optional.empty());
                            case "FAILED" -> switch (frame.path("result").path("failureCode").asString("")) {
                                case "MODEL_UNAVAILABLE" -> new RunResult(RunStatus.FAILED, Optional.empty(),
                                        Optional.of(new Failure(FailureCode.RUNTIME_ERROR, "客户端未接受模型或推理强度，本轮未发送，请重新选择")));
                                case "AUTHENTICATION_FAILED" -> failure(RunStatus.FAILED, provider() == Provider.DEEPSEEK_HARNESS
                                        ? FailureCode.AUTHENTICATION_FAILED : FailureCode.RUNTIME_ERROR);
                                default -> failure(RunStatus.FAILED, FailureCode.RUNTIME_ERROR);
                            };
                            default -> failure(RunStatus.UNKNOWN, FailureCode.PROTOCOL_ERROR);
                        };
                    }
                    event(frame);
                }
                return failure(RunStatus.UNKNOWN, FailureCode.CONNECTION_LOST);
            } catch (IOException unavailable) {
                return failure(RunStatus.FAILED, FailureCode.START_FAILED);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return failure(RunStatus.UNKNOWN, FailureCode.CONNECTION_LOST);
            } catch (RuntimeException malformed) {
                return failure(RunStatus.UNKNOWN, FailureCode.PROTOCOL_ERROR);
            }
        }

        private void event(JsonNode frame) {
            var params = frame.path("params");
            switch (frame.path("method").asString("")) {
                case "summer/agent/session" -> {
                    String id = params.path("sessionId").asString("");
                    if (!validSession(id) || session != null && !session.id().equals(id)) throw new IllegalArgumentException();
                    session = new SessionRef(provider(), id);
                    emit(new SessionBound(session));
                }
                case "summer/agent/contextUsage" -> {
                    var usage = contextUsage(params);
                    if (session != null && usage != null) emit(usage);
                }
                case "summer/agent/text" -> {
                    String delta = params.path("text").asString("");
                    text.append(delta, 0, Math.min(delta.length(), 65536 - text.length()));
                    emit(new TextDelta("answer", delta));
                }
                case "summer/agent/step" -> emit(new StepChanged(params.path("id").asString(""),
                        "tool", params.path("label").asString(""), StepState.valueOf(params.path("state").asString(""))));
                case "summer/agent/approval" -> {
                    UUID id = UUID.fromString(frame.path("id").asString(""));
                    String summary = params.path("summary").asString("");
                    var pending = new Approval();
                    if (approvals.size() >= 128 || approvals.putIfAbsent(id, pending) != null) throw new IllegalArgumentException();
                    if (!writable || stopping || summary.isBlank() || summary.length() > 16384) {
                        send(Map.of("id", id, "result", Map.of("allow", false)));
                    } else emit(new InteractionRequested(id, pending.expires, new ApprovalRequest("TOOL", summary)));
                }
                case "summer/agent/resolved" -> {
                    UUID id = UUID.fromString(params.path("id").asString(""));
                    var pending = approvals.remove(id);
                    if (pending != null) emit(new InteractionClosed(id, pending.decision == null
                            ? InteractionEnd.WITHDRAWN : InteractionEnd.ANSWERED));
                }
                default -> throw new IllegalArgumentException();
            }
        }
    }
}
