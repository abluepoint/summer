package com.abluepoint.summer.sample.development;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import com.abluepoint.summer.sample.development.ExecutionRuntimeDirectory.Option;
import java.util.Set;
import java.util.UUID;
import java.util.Comparator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.security.access.AccessDeniedException;
import com.abluepoint.summer.sample.development.ManagedRuntimeDirectory.ManagedAppServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Authenticated, sequenced execution and file channels shared by all Summer Client providers. */
@Component
public final class RemoteCodexChannel {
    private static final int MAX_CONNECTIONS = 12;
    private static final int MAX_BATCH = 32;
    private static final long LEASE = Duration.ofSeconds(45).toNanos();
    private final String runtimeId;
    private final AgentRuntime.Provider provider;
    private final ClientAgentRuntime agent;
    private final RuntimeRateLimits limits = new RuntimeRateLimits();
    private final String enterprise;
    private final String account;
    private final Path workspace;
    private final List<Path> roots;
    private final boolean allProjects;
    private final boolean followCodexRoots;
    private final Set<UUID> projects;
    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<UUID, Connection> live = new HashMap<>();
    private final Map<Packet, CompletableFuture<AgentRuntime.ControlReceipt>> receipts = new java.util.IdentityHashMap<>();
    private final ArrayDeque<Command> outbound = new ArrayDeque<>();
    private String fileCredentialHash;
    private UUID peer;
    private UUID session;
    private long stream;
    private long queued;
    private long acknowledged;
    private long received;
    private long seen;
    private volatile boolean rathole;
    private final Map<String, ManagedConnection> managed = new ConcurrentHashMap<>();

    private record ManagedConnection(ManagedAppServer settings, RemoteCodexChannel channel) {}

    @org.springframework.beans.factory.annotation.Autowired
    public RemoteCodexChannel(@Value("${summer.development.execution.remote.runtime-id:}") String runtimeId,
                              @Value("${summer.development.execution.remote.tenant-id:${summer.development.execution.remote.enterprise-id:}}") String enterprise,
                              @Value("${summer.development.execution.remote.account:}") String account,
                              @Value("${summer.development.execution.remote.workspace:}") String workspace,
                              @Value("${summer.development.execution.remote.roots:}") List<String> roots,
                              @Value("${summer.development.execution.remote.projects:}") List<String> projects) {
        this(runtimeId, enterprise, account, workspace, roots, projects, AgentRuntime.Provider.CODEX_APP_SERVER);
    }

    private RemoteCodexChannel(String runtimeId, String enterprise, String account, String workspace,
                               List<String> roots, List<String> projects, AgentRuntime.Provider provider) {
        this.provider = provider;
        this.agent = provider == AgentRuntime.Provider.CODEX_APP_SERVER ? null : new ClientAgentRuntime(this);
        this.runtimeId = runtimeId;
        this.enterprise = enterprise;
        this.account = account;
        this.workspace = Path.of(workspace);
        this.followCodexRoots = roots.equals(List.of("*"));
        this.roots = followCodexRoots ? List.of() : roots.stream().filter(s -> !s.isBlank()).map(Path::of).toList();
        // Opt in explicitly. An absent/empty ID list must never widen an existing deployment.
        this.allProjects = projects.equals(List.of("*"));
        this.projects = allProjects ? Set.of() :
                Set.copyOf(projects.stream().filter(s -> !s.isBlank()).map(UUID::fromString).toList());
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

    public Optional<Boolean> connectionOnline(String tenant, String id) {
        var connection = managed(tenant, id);
        if (connection != null) return Optional.of(connection.online());
        return bound(tenant, id) ? Optional.of(online()) : Optional.empty();
    }

    public RemoteCodexChannel managed(String tenant, String id) {
        var entry = managed.get(id);
        return entry != null && enterprise.equals(tenant) ? entry.channel() : null;
    }

    RemoteCodexChannel addManaged(ManagedAppServer settings) {
        List<String> allowed = runtimeId.equals(settings.id()) ? roots.stream().map(Path::toString).toList() : List.of();
        var channel = new RemoteCodexChannel(settings.id(), enterprise, account, settings.workspace(), allowed, List.of(), settings.provider());
        channel.useRathole();
        managed.put(settings.id(), new ManagedConnection(settings, channel));
        return channel;
    }

    void removeManaged(String id) {
        var entry = managed.remove(id);
        if (entry != null) entry.channel().invalidate(id);
    }

    RemoteCodexChannel forExecution(UUID id) {
        if (id != null) {
            var entry = managed.get(id.toString());
            if (entry != null) return entry.channel();
            if (!runtimeId.equals(id.toString())) throw new IllegalArgumentException("Unbound Codex runtime");
        } else {
            var primary = managed.get(runtimeId);
            if (primary != null) return primary.channel();
        }
        return this;
    }

    RemoteCodexChannel modelConnection() {
        var primary = forExecution(null);
        if (primary.online()) return primary;
        return managed.values().stream().map(ManagedConnection::channel).filter(RemoteCodexChannel::online)
                .findFirst().orElse(primary);
    }

    public boolean acceptsRathole(String tenant, String id) {
        return rathole && bound(tenant, id);
    }

    void useRathole() { rathole = true; }

    public boolean configured() { return !runtimeId.isEmpty(); }

    private static boolean validRoot(Path path) {
        return path.isAbsolute() && path.equals(path.normalize()) && path.getNameCount() > 1;
    }

    public AgentRuntime.Provider provider() { return provider; }
    public AgentRuntime executor(UUID id, AgentRuntime.Provider provider, AgentRuntime codex) {
        var link = forExecution(id);
        if (link.provider != provider) throw new IllegalArgumentException("Execution provider changed");
        return link.agent == null ? codex : link.agent;
    }

    public String runtimeId() { return runtimeId; }

    AgentExecutionSessions.Owner owner() { return new AgentExecutionSessions.Owner(enterprise, account); }
    Path workspace() { return workspace; }

    public String defaultWorkspace(String tenant) {
        return configured() && enterprise.equals(tenant) ? workspace.toString() : null;
    }
    List<Path> roots() { return roots; }

    // Only the authenticated execution host can identify usable native project
    // directories. Never interpret an execution root or its children as projects.
    List<String> nativeProjectDirectories() throws IOException, InterruptedException {
        if (provider == AgentRuntime.Provider.CODEX_APP_SERVER) return List.of();
        try (var rpc = CodexQueries.connectorQuery(this::open, Duration.ofSeconds(5))) {
            var result = rpc.call("summer/agent/projects", Map.of()).path("directories");
            if (!result.isArray()) throw new IOException("Missing native project catalog");
            return result.valueStream().filter(JsonNode::isString).map(JsonNode::asString)
                    .filter(RemoteCodexChannel::validProjectDirectory).distinct().toList();
        }
    }

    static boolean validProjectDirectory(String value) {
        if (value.length() > 4096 || value.chars().anyMatch(Character::isISOControl)) return false;
        var path = Path.of(value);
        if (!validRoot(path) || !path.toString().equals(value)) return false;
        for (var part : path) if (part.toString().startsWith(".")) return false;
        return true;
    }

    boolean permitsAgentDirectory(Path directory) {
        if (permitsWorkspace(this, directory, null)) return true;
        if (!validProjectDirectory(directory.toString())) return false;
        try {
            return nativeProjectDirectories().contains(directory.toString());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException unavailable) {
            return false;
        }
    }

    boolean includesProject(UUID id, Path directory) {
        return (allProjects || projects.contains(id)) && validRoot(directory)
                && (followCodexRoots || directory.startsWith(workspace) || roots.stream().anyMatch(directory::startsWith));
    }

    // Only roots from a freshly resolved desktop project can extend the primary workspace.
    boolean permitsWorkspace(RemoteCodexChannel channel, Path directory, CodexDesktopHistory.Source project) {
        if (!validRoot(directory) || project != null && !project.roots().contains(directory.toString())) return false;
        return directory.startsWith(channel.workspace) || channel.roots.stream().anyMatch(directory::startsWith)
                || followCodexRoots && project != null && runtimeId.equals(channel.runtimeId)
                    && includesProject(project.id(), directory);
    }

    List<ExecutionProjects.Project> projects(List<CodexDesktopHistory.Source> sources) {
        return sources.stream()
                .flatMap(source -> source.roots().stream().map(Path::of)
                        .filter(path -> includesProject(source.id(), path))
                        .limit(1).map(path -> new ExecutionProjects.Project(source.id(), source.name(), UUID.fromString(runtimeId),
                                path.toString(), null, null, 0, source.id())))
                .toList();
    }

    public List<Option> onlineChoices(String tenant, Set<UUID> allowed) {
        if (!enterprise.equals(tenant) || allowed.isEmpty()) return List.of();
        var options = new java.util.ArrayList<Option>();
        UUID primary = UUID.fromString(runtimeId);
        if (allowed.contains(primary) && !managed.containsKey(runtimeId) && online())
            options.add(new Option(primary, "Codex App Server", workspace.toString(), 1));
        managed.values().stream().filter(entry -> allowed.contains(UUID.fromString(entry.settings().id())))
                .filter(entry -> entry.channel().online())
                .sorted(Comparator.comparing(entry -> entry.settings().name()))
                .forEach(entry -> {
                    var settings = entry.settings();
                    options.add(new Option(UUID.fromString(settings.id()), settings.name(), settings.workspace(),
                            settings.maxConcurrency(), settings.repositoryId(), settings.repositoryDirectory(), settings.provider()));
                });
        return List.copyOf(options);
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
                            || "closed".equals(packet.kind()) && (packet.frame() == null || packet.frame().isNull())))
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
                    // Release the peer's process slot too, even when its stdio reader exited first.
                    connection.close();
                    connection.fault.accept(AgentRuntime.FailureCode.CONNECTION_LOST);
                }
            }
            received++;
        }
        return received;
    }

    private boolean expired() { return System.nanoTime() - seen >= LEASE; }

    synchronized UUID modelSession() { return online() ? session : null; }

    AgentRuntime.RateLimits rateLimits() throws IOException {
        UUID current = modelSession();
        if (current == null) throw new IOException("Runtime unavailable");
        var result = limits.read(this::open, provider, current);
        if (!current.equals(modelSession())) throw new IOException("Runtime reconnected");
        return result;
    }

    synchronized boolean online() {
        return peer != null && !expired();
    }

    public synchronized void invalidate(String id) {
        if (runtimeId.equals(id)) disconnect();
        var entry = managed.get(id);
        if (entry != null) entry.channel().invalidate(id);
    }

    private void disconnect() {
        live.values().forEach(connection -> connection.fault.accept(AgentRuntime.FailureCode.CONNECTION_LOST));
        live.clear();
        outbound.clear();
        receipts.values().forEach(receipt -> receipt.complete(AgentRuntime.ControlReceipt.DELIVERY_UNKNOWN));
        receipts.clear();
        fileCredentialHash = null;
        peer = null;
        session = null;
        queued = acknowledged = received = 0;
        notifyAll();
    }

    synchronized void setProjectFilesCredential(Subscription subscription, String credentialHash) {
        if (subscription.session().equals(session) && subscription.stream() == stream)
            fileCredentialHash = credentialHash;
    }

    /** Only a bridge advertising file access on this authenticated session can handle the call. */
    public Optional<JsonNode> projectFiles(ProjectFiles.ProjectRef project, String credentialHash,
                                          String operation, List<String> path, Map<String, ?> args) throws IOException {
        String id = project.runtimeId().toString();
        var link = managed(project.tenantId(), id);
        if (link == null) link = this;
        var workspace = project.workspace();
        try {
            CodexQueries query;
            synchronized (link) {
                if (!link.bound(project.tenantId(), id) || !credentialHash.equals(link.fileCredentialHash))
                    return Optional.empty();
                if (workspace == null || ("add".equals(operation) && !workspace.writable()))
                    throw new AccessDeniedException("项目文件权限不足");
                query = CodexQueries.connectorQuery(link::open, Duration.ofSeconds(30));
            }
            try (query) {
                return Optional.of(callProjectFiles(query, workspace.directory(), operation, path, args));
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw ProjectFiles.ReturnCode.RUNTIME_UNAVAILABLE.failure("文件请求已中断，请核对文件状态后再试");
        } catch (IOException failed) {
            throw ProjectFiles.ReturnCode.RUNTIME_UNAVAILABLE.failure("项目文件连接中断或超时，请核对文件状态后再试");
        }
    }

    private static JsonNode callProjectFiles(CodexQueries rpc, String directory, String operation,
                                             List<String> path, Map<String, ?> args)
            throws IOException, InterruptedException {
        var params = new HashMap<String, Object>(args);
        // 8 MiB uploads exceed the bridge frame limit once encoded. Keep chunks on this channel only.
        if (params.remove("content") instanceof byte[] bytes) {
            String content = java.util.Base64.getEncoder().encodeToString(bytes);
            int chunk = 4 * 1024 * 1024;
            int offset = 0;
            while (content.length() - offset > chunk) {
                var ack = rpc.call("summer/projectFiles/chunk",
                        Map.of("offset", offset, "data", content.substring(offset, offset + chunk)));
                offset += chunk;
                if (ack.path("offset").asInt(-1) != offset) throw new IOException("File chunk rejected");
            }
            params.put("offset", offset);
            params.put("content", content.substring(offset));
        }
        return rpc.call("summer/projectFiles", Map.of("directory", directory,
                "operation", operation, "path", path, "args", params));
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
