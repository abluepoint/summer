package com.abluepoint.summer.sample.development;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Multiplexes Codex protocol connections on the runtime's authenticated outbound HTTPS requests. */
@Component
public final class RemoteCodexChannel {
    private static final int MAX_CONNECTIONS = 12;
    private static final int MAX_BATCH = 32;
    private static final long LEASE = Duration.ofSeconds(45).toNanos();
    private final String runtimeId;
    private final String enterprise;
    private final String account;
    private final Path workspace;
    private final List<Path> roots;
    private final Set<UUID> projects;
    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<UUID, Connection> live = new HashMap<>();
    private final Map<Packet, CompletableFuture<AgentRuntime.ControlReceipt>> receipts = new java.util.IdentityHashMap<>();
    private final ArrayDeque<Command> outbound = new ArrayDeque<>();
    private UUID peer;
    private UUID session;
    private long stream;
    private long queued;
    private long acknowledged;
    private long received;
    private long seen;
    private volatile boolean rathole;

    public RemoteCodexChannel(@Value("${summer.development.execution.remote.runtime-id:}") String runtimeId,
                              @Value("${summer.development.execution.remote.enterprise-id:}") String enterprise,
                              @Value("${summer.development.execution.remote.account:}") String account,
                              @Value("${summer.development.execution.remote.workspace:}") String workspace,
                              @Value("${summer.development.execution.remote.roots:}") List<String> roots,
                              @Value("${summer.development.execution.remote.projects:}") List<String> projects) {
        this.runtimeId = runtimeId;
        this.enterprise = enterprise;
        this.account = account;
        this.workspace = Path.of(workspace);
        this.roots = roots.stream().filter(s -> !s.isBlank()).map(Path::of).toList();
        this.projects = Set.copyOf(projects.stream().filter(s -> !s.isBlank()).map(UUID::fromString).toList());
        if (configured()) {
            UUID.fromString(runtimeId);
            if (enterprise.isBlank() || account.isBlank() || !validRoot(this.workspace)
                    || this.roots.stream().anyMatch(root -> !validRoot(root)))
                throw new IllegalArgumentException("Remote Codex requires explicit tenant, owner and workspace roots");
        }
    }

    public boolean accepts(String tenant, String id) {
        return !rathole && bound(tenant, id);
    }

    private boolean bound(String tenant, String id) {
        return !runtimeId.isEmpty() && runtimeId.equals(id) && enterprise.equals(tenant);
    }

    public Optional<Boolean> ratholeOnline(String tenant, String id) {
        return rathole && bound(tenant, id) ? Optional.of(online()) : Optional.empty();
    }

    void useRathole() { rathole = true; }

    boolean configured() { return !runtimeId.isEmpty(); }

    private static boolean validRoot(Path path) {
        return path.isAbsolute() && path.equals(path.normalize()) && path.getNameCount() > 1;
    }

    String runtimeId() { return runtimeId; }

    AgentExecutionSessions.Owner owner() { return new AgentExecutionSessions.Owner(enterprise, account); }
    Path workspace() { return workspace; }
    List<Path> roots() { return roots; }

    List<ExecutionProjects.Project> projects(List<CodexDesktopHistory.Source> sources) {
        return sources.stream().filter(source -> projects.contains(source.id()))
                .flatMap(source -> source.roots().stream().map(Path::of)
                        .filter(path -> validRoot(path) && (path.startsWith(workspace) || roots.stream().anyMatch(path::startsWith)))
                        .limit(1).map(path -> new ExecutionProjects.Project(source.id(), source.name(), UUID.fromString(runtimeId),
                                path.toString(), null, null, 0, source.id())))
                .toList();
    }

    ExecutionRuntimeDirectory directory() {
        return new ExecutionRuntimeDirectory() {
            @Override public List<Path> roots() { return roots; }
            @Override public boolean configuredFor(String subject) { return account.equals(subject); }
            @Override public List<Option> choices(String tenant, String subject) {
                if (!online() || !account.equals(subject) || !enterprise.equals(tenant)) return List.of();
                return List.of(new Option(UUID.fromString(runtimeId), "Codex App Server", workspace.toString(), 1));
            }
            @Override public OptionalInt maxConcurrency(String tenant, String subject, UUID id) {
                return choices(tenant, subject).stream().filter(option -> option.id().equals(id))
                        .mapToInt(Option::maxConcurrency).findFirst();
            }
        };
    }

    public record Packet(UUID channel, String kind, JsonNode frame) {}
    public record Command(long sequence, Packet packet) {}
    public record Subscription(UUID session, long stream, long cursor) {}
    public record Batch(UUID client, UUID session, long commandAck, long firstSequence, List<Packet> packets) {}

    public synchronized Subscription subscribe(UUID client, UUID resume) throws IOException {
        if (client == null) throw new IllegalArgumentException("Missing Codex connector identity");
        if (peer != null && expired()) disconnect();
        if (peer == null) {
            if (resume != null) throw new IOException("Codex connector session expired");
            peer = client;
            session = UUID.randomUUID();
            seen = System.nanoTime();
        }
        if (!peer.equals(client) || (resume != null && !resume.equals(session)))
            throw new IOException("Another Codex connector owns this runtime");
        notifyAll();
        return new Subscription(session, ++stream, acknowledged);
    }

    public synchronized boolean current(Subscription subscription) {
        return subscription.session().equals(session) && subscription.stream() == stream && !expired();
    }

    public synchronized Command next(Subscription subscription, long cursor) throws InterruptedException {
        long until = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (current(subscription)) {
            for (var command : outbound) {
                if (command.sequence() > cursor) return command;
            }
            long remaining = until - System.nanoTime();
            if (remaining <= 0) return null;
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
        }
        return null;
    }

    public synchronized long receive(Batch input) throws IOException {
        if (input == null || input.client() == null || input.session() == null || input.packets() == null
                || input.packets().size() > MAX_BATCH || input.commandAck() < 0 || input.firstSequence() < 1
                || input.firstSequence() > Long.MAX_VALUE - MAX_BATCH)
            throw new IllegalArgumentException("Invalid Codex connector batch");
        if (peer == null || expired() || !peer.equals(input.client()) || !session.equals(input.session()))
            throw new IOException("Codex connector session expired");
        if (input.commandAck() > queued || input.firstSequence() > received + 1)
            throw new IllegalArgumentException("Invalid Codex connector sequence");
        for (var packet : input.packets()) {
            if (packet == null || packet.channel() == null
                    || !("frame".equals(packet.kind()) && packet.frame() != null && packet.frame().isObject()
                            || "closed".equals(packet.kind()) && packet.frame() == null))
                throw new IllegalArgumentException("Invalid Codex connector packet");
        }

        seen = System.nanoTime();
        acknowledged = Math.max(acknowledged, input.commandAck());
        while (!outbound.isEmpty() && outbound.getFirst().sequence() <= acknowledged) {
            var receipt = receipts.remove(outbound.removeFirst().packet());
            if (receipt != null) receipt.complete(AgentRuntime.ControlReceipt.ACCEPTED);
        }
        long sequence = input.firstSequence();
        for (var packet : input.packets()) {
            if (sequence++ <= received) continue;
            var connection = live.get(packet.channel());
            if (connection != null) {
                if ("frame".equals(packet.kind())) connection.receive.accept(packet.frame());
                else {
                    live.remove(packet.channel());
                    connection.fault.accept(AgentRuntime.FailureCode.CONNECTION_LOST);
                }
            }
            received++;
        }
        return received;
    }

    private boolean expired() { return System.nanoTime() - seen >= LEASE; }

    synchronized boolean online() {
        return peer != null && !expired();
    }

    public synchronized void invalidate(String id) {
        if (runtimeId.equals(id)) disconnect();
    }

    private void disconnect() {
        live.values().forEach(connection -> connection.fault.accept(AgentRuntime.FailureCode.CONNECTION_LOST));
        live.clear();
        outbound.clear();
        receipts.values().forEach(receipt -> receipt.complete(AgentRuntime.ControlReceipt.DELIVERY_UNKNOWN));
        receipts.clear();
        peer = null;
        session = null;
        queued = acknowledged = received = 0;
        notifyAll();
    }

    CodexConnection open(Consumer<JsonNode> receive, Consumer<AgentRuntime.FailureCode> fault) throws IOException {
        synchronized (this) {
            if (!online()) {
                disconnect();
                throw new IOException("Codex runtime is offline");
            }
            if (live.size() >= MAX_CONNECTIONS) throw new IOException("Codex runtime is busy");
            var connection = new Connection(receive, fault);
            if (!queue(new Packet(connection.id, "open", null))) throw new IOException("Codex connector is busy");
            live.put(connection.id, connection);
            return connection;
        }
    }

    private boolean queue(Packet packet) {
        if (outbound.size() >= 128) return false;
        outbound.addLast(new Command(++queued, packet));
        notifyAll();
        return true;
    }

    private final class Connection implements CodexConnection {
        private final UUID id = UUID.randomUUID();
        private final Consumer<JsonNode> receive;
        private final Consumer<AgentRuntime.FailureCode> fault;

        Connection(Consumer<JsonNode> receive, Consumer<AgentRuntime.FailureCode> fault) {
            this.receive = receive;
            this.fault = fault;
        }

        @Override public boolean send(Object frame, CompletableFuture<AgentRuntime.ControlReceipt> receipt) {
            synchronized (RemoteCodexChannel.this) {
                var packet = new Packet(id, "frame", json.valueToTree(frame));
                if (!online() || live.get(id) != this || !queue(packet)) return false;
                if (receipt != null) receipts.put(packet, receipt);
                return true;
            }
        }

        @Override public void close() {
            synchronized (RemoteCodexChannel.this) {
                if (live.remove(id, this) && !queue(new Packet(id, "close", null))) disconnect();
            }
        }
    }
}
