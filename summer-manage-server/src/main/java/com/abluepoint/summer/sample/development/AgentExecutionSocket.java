package com.abluepoint.summer.sample.development;

import com.abluepoint.summer.sample.identity.AgentTaskNotifications;
import com.abluepoint.summer.mvc.validate.Style;
import com.abluepoint.summer.sample.identity.SessionStreamAccess;
import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.socket.*;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

import static com.abluepoint.summer.sample.development.AgentExecutionSessions.*;

@Component
final class AgentExecutionSocket extends TextWebSocketHandler implements HandshakeInterceptor, WebSocketConfigurer {
    private static final String BASE = "/api/v1/enterprises/{enterpriseId}/agent-executions";
    private static final String CHAT = "/{chatId}";
    private static final String TURN = CHAT + "/turns/{runId}";
    private final AgentTaskNotifications notifications;
    private final AgentExecutionProfiles profiles;
    private final AgentProjectLookup lookup;
    private final SessionStreamAccess sessions;
    private final BusinessResourceAccess access;
    private final ObjectMapper json;
    private final Map<String, Style> styles;
    private final ConcurrentMap<Owner, Group> clients = new ConcurrentHashMap<>();

    AgentExecutionSocket(AgentExecutionProfiles profiles, ExecutionProjects projects, SessionStreamAccess sessions,
                         BusinessResourceAccess access, ObjectMapper json, Map<String, Style> styles,
                         AgentTaskNotifications notifications) {
        this.notifications = notifications;
        this.profiles = profiles;
        this.lookup = new AgentProjectLookup(profiles, projects);
        this.sessions = sessions;
        this.access = access;
        this.json = json;
        this.styles = styles;
    }

    @Override public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(this, "/ws/v1/agent-executions").addInterceptors(this);
    }

    @Override public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                             WebSocketHandler handler, Map<String, Object> attributes) {
        if (!(request instanceof ServletServerHttpRequest servlet)
                || !(servlet.getServletRequest().getUserPrincipal() instanceof Authentication actor)
                || servlet.getServletRequest().getSession(false) == null || request.getHeaders().getOrigin() == null) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        String tenant = servlet.getServletRequest().getParameter("tenantId");
        String legacy = servlet.getServletRequest().getParameter("enterpriseId");
        if (tenant == null) tenant = legacy;
        else if (legacy != null && !tenant.equals(legacy)) return false;
        if (tenant == null || tenant.isBlank() || tenant.length() > 128) return false;
        var client = new Client(new Owner(tenant, actor.getName()), actor, sessions.capture(servlet.getServletRequest(), actor));
        try { client.require("GET", ""); }
        catch (AccessDeniedException denied) { response.setStatusCode(HttpStatus.FORBIDDEN); return false; }
        attributes.put("agent", client);
        return true;
    }

    @Override public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                         WebSocketHandler handler, Exception exception) {}

    @Override public void afterConnectionEstablished(WebSocketSession socket) throws IOException {
        Client client = (Client) socket.getAttributes().get("agent");
        socket.setTextMessageSizeLimit(65536);
        client.socket = socket;
        clients.compute(client.owner, (key, group) -> {
            if (group == null) group = new Group(client.owner, client.execution);
            if (group.members.size() < 12) {
                client.group = group;
                group.members.add(client);
            }
            return group;
        });
        if (client.group == null) { socket.close(CloseStatus.POLICY_VIOLATION); return; }
        client.execution.listeners.add(client);
        client.worker = Thread.startVirtualThread(client::stream);
    }

    @Override public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) {
        Client c = (Client) socket.getAttributes().get("agent");
        c.execution.listeners.remove(c);
        clients.computeIfPresent(c.owner, (key, group) -> {
            group.members.remove(c);
            if (!group.members.isEmpty()) return group;
            group.worker.interrupt();
            return null;
        });
        if (c.worker != null) c.worker.interrupt();
    }

    @Override protected void handleTextMessage(WebSocketSession socket, TextMessage message) throws IOException {
        Client client = (Client) socket.getAttributes().get("agent");
        JsonNode frame;
        try { frame = json.readTree(message.getPayload()); }
        catch (RuntimeException invalid) { socket.close(CloseStatus.BAD_DATA); return; }
        if (!frame.path("id").isIntegralNumber() || !frame.path("params").isObject()) {
            socket.close(CloseStatus.BAD_DATA);
            return;
        }
        long id = frame.get("id").asLong();
        try {
            var result = client.call(frame.path("method").asString(""), frame.get("params"));
            client.send(Map.of("id", id, "result", result));
        } catch (AccessDeniedException denied) {
            socket.close(CloseStatus.POLICY_VIOLATION);
        } catch (ResponseStatusException e) {
            client.reject(id, e.getStatusCode().value(), Objects.requireNonNullElse(e.getReason(), "执行会话不存在或已过期"));
        } catch (IllegalArgumentException invalid) {
            client.reject(id, 400, "执行参数或方法无效");
        } catch (RuntimeException failure) {
            client.reject(id, 503, "执行服务暂不可用，请刷新确认执行状态");
        }
    }

    private static String string(JsonNode params, String key) {
        if (!params.path(key).isString()) throw new IllegalArgumentException();
        return params.get(key).asString();
    }

    private static UUID uuid(JsonNode params, String key) {
        String value = string(params, key);
        if (value.length() != 36) throw new IllegalArgumentException();
        return UUID.fromString(value);
    }

    private String field(JsonNode params, String key, String style) {
        if (!params.has(key) && !key.equals("prompt")) return null;
        String value = string(params, key);
        if (!styles.get(style).validate(value)) throw new IllegalArgumentException();
        return value;
    }

    // One reconciliation job for all tabs of an owner. Slow history reads never block live output.
    private final class Group {
        final Set<Client> members = ConcurrentHashMap.newKeySet();
        final BlockingQueue<Boolean> dirty = new ArrayBlockingQueue<>(1);
        final Thread worker;

        Group(Owner owner, AgentExecutionSessions execution) {
            worker = Thread.startVirtualThread(() -> {
                try {
                    while (!Thread.currentThread().isInterrupted()) {
                        dirty.poll(12, TimeUnit.SECONDS);
                        Thread.sleep(80);
                        dirty.clear();
                        var recipients = members.stream().filter(c -> c.listening && c.authorized()).toList();
                        if (recipients.isEmpty()) continue;
                        try {
                            var usage = execution.concurrency(owner);
                            for (var c : recipients) c.usage(usage);
                            var next = execution.list(owner, lookup.projects().list(owner));
                            for (var c : recipients) c.publish(next);
                        } catch (RuntimeException unavailable) {
                            recipients.forEach(c -> c.close(CloseStatus.SERVER_ERROR));
                        }
                    }
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
            });
        }
    }

    private record Desktop(UUID chat, UUID project, long token, Detail previous) {}
    private record Watch(UUID chat, UUID turn, long revision, long token, Turn previous) {}

    private final class Client implements Listener {
        final Owner owner;
        final Authentication actor;
        final BooleanSupplier active;
        final AgentExecutionSessions execution;
        final BlockingQueue<Boolean> wake = new ArrayBlockingQueue<>(1);
        volatile boolean listening;
        Group group;
        volatile Watch watch;
        volatile Desktop desktop;
        volatile Thread worker;
        WebSocketSession socket;
        Index index;
        List<RuntimeConcurrency> concurrency;

        Client(Owner owner, Authentication actor, BooleanSupplier active) {
            this.owner = owner;
            this.actor = actor;
            this.active = active;
            execution = profiles.forOwner(owner);
        }

        void require(String method, String path) {
            if (!active.getAsBoolean() || !access.requireHttp(Domain.tenant(owner.tenantId()), actor, method,
                    BASE + path, "enterprise.agent-execution.run")) throw new AccessDeniedException("Agent 执行权限不足");
        }

        synchronized void send(Object frame) throws IOException {
            if (socket.isOpen()) socket.sendMessage(new TextMessage(json.writeValueAsString(frame)));
        }

        void reject(long id, int status, String message) throws IOException {
            send(Map.of("id", id, "error", Map.of("code", -32000, "message", message, "data", Map.of("status", status))));
        }

        Object call(String method, JsonNode p) {
            switch (method) {
                case "thread/list" -> {
                    require("GET", "");
                    listening = true;
                    group.dirty.offer(true);
                    return true;
                }
                case "thread/unsubscribe" -> {
                    require("GET", "");
                    synchronized (this) { desktop = null; }
                    synchronized (this) { watch = null; }
                    return true;
                }
                case "thread/read" -> {
                    var project = p.has("projectId") ? uuid(p, "projectId") : null;
                    require("GET", project == null ? CHAT : "/projects/{projectId}/sessions/{chatId}");
                    if (!p.path("token").isIntegralNumber()) throw new IllegalArgumentException();
                    synchronized (this) { watch = null; }
                    synchronized (this) { desktop = new Desktop(uuid(p, "threadId"), project, p.get("token").asLong(), null); }
                    wake.offer(true);
                    return true;
                }
                case "summer/session/sync" -> {
                    synchronized (this) { desktop = null; }
                    require("GET", TURN + "/updates");
                    if (!p.path("revision").isIntegralNumber() || !p.path("token").isIntegralNumber())
                        throw new IllegalArgumentException();
                    var chat = uuid(p, "threadId");
                    var turn = uuid(p, "turnId");
                    execution.snapshot(owner, chat, turn, p.get("revision").asLong());
                    synchronized (this) { watch = new Watch(chat, turn, p.get("revision").asLong(), p.get("token").asLong(), null); }
                    wake.offer(true);
                    return true;
                }
                case "thread/fork" -> {
                    require("POST", CHAT + "/branches/{branchRequestId}");
                    return execution.createBranch(owner, uuid(p, "threadId"), uuid(p, "requestId"));
                }
                case "turn/start" -> {
                    require("POST", TURN);
                    var chat = uuid(p, "threadId");
                    var policy = field(p, "permissionPolicy", "agentPermissionPolicyStyle");
                    var runId = uuid(p, "turnId");
                    return execution.submit(owner, chat, runId, field(p, "prompt", "agentPromptStyle").strip(),
                            field(p, "model", "agentModelStyle"), field(p, "effort", "agentEffortStyle"),
                            policy == null ? null : AgentRuntime.PermissionPolicy.valueOf(policy), TurnAttachments.EMPTY,
                            p.has("runtimeId") ? uuid(p, "runtimeId") : null, field(p, "serviceTier", "agentServiceTierStyle"),
                            lookup.projectForTurn(owner, chat, p.has("projectId") ? uuid(p, "projectId") : null),
                            notifications.onSuccess(actor));
                }
                case "turn/interrupt" -> {
                    require("POST", TURN + ":stop");
                    return execution.stop(owner, uuid(p, "threadId"), uuid(p, "turnId")).toCompletableFuture().join();
                }
                case "summer/approval/respond" -> {
                    require("POST", TURN + "/approvals/{approvalId}");
                    if (!p.path("allow").isBoolean()) throw new IllegalArgumentException();
                    return execution.approve(owner, uuid(p, "threadId"), uuid(p, "turnId"), uuid(p, "approvalId"),
                            p.get("allow").asBoolean()).toCompletableFuture().join();
                }
                default -> throw new IllegalArgumentException();
            }
        }

        @Override public void changed(Owner source, UUID chat, boolean lifecycle) {
            if (lifecycle && source.tenantId().equals(owner.tenantId())) group.dirty.offer(true);
            var current = watch;
            if (current != null && owner.equals(source) && current.chat.equals(chat)) wake.offer(true);
        }

        void stream() {
            try {
                while (socket.isOpen()) {
                    if (desktop == null) wake.take();
                    else wake.poll(2, TimeUnit.SECONDS);
                    Thread.sleep(45);
                    wake.clear();
                    var current = watch;
                    if (current != null) update(current);
                    var external = desktop;
                    if (external != null) readDesktop(external);
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } catch (Exception failure) {
                try { socket.close(failure instanceof AccessDeniedException ? CloseStatus.POLICY_VIOLATION : CloseStatus.SERVER_ERROR); }
                catch (IOException ignored) {}
            }
        }

        // External Codex writers do not emit Summer events. Only follow the visible running thread.
        void readDesktop(Desktop d) throws IOException {
            require("GET", d.project == null ? CHAT : "/projects/{projectId}/sessions/{chatId}");
            Detail detail;
            if (d.project == null) detail = execution.detail(owner, d.chat);
            else {
                var project = lookup.project(owner, d.project);
                if (project.codexProjectId() == null) throw new AccessDeniedException("Project unavailable");
                detail = execution.desktopHistory(owner, project.runtimeId()).read(d.chat, project, null);
            }
            if (desktop != d || detail.equals(d.previous)) return;
            boolean running = Boolean.TRUE.equals(detail.session().desktopRunning())
                    || (!detail.turns().isEmpty() && "DESKTOP_RUNNING".equals(detail.turns().getLast().status()));
            int prefix = 0;
            var turns = detail.turns();
            if (d.previous != null) {
                var before = d.previous.turns();
                while (prefix < Math.min(turns.size(), before.size()) && turns.get(prefix).equals(before.get(prefix))) prefix++;
            }
            var tail = new Detail(detail.session(), turns.subList(prefix, turns.size()), detail.permissionPolicy(),
                    detail.contextUsage(), detail.liveRevision());
            synchronized (this) {
                if (desktop != d) return;
                send(Map.of("method", "summer/session/detail", "params", Map.of("token", d.token, "detail", tail,
                        "prefix", prefix, "running", running)));
                desktop = running ? new Desktop(d.chat, d.project, d.token, detail) : null;
            }
        }

        void close(CloseStatus status) {
            try { socket.close(status); } catch (IOException ignored) {}
        }

        boolean authorized() {
            try {
                require("GET", "");
                require("GET", "/concurrency");
                return socket.isOpen();
            } catch (RuntimeException denied) {
                close(CloseStatus.POLICY_VIOLATION);
                return false;
            }
        }

        void usage(List<RuntimeConcurrency> usage) {
            if (usage.equals(concurrency)) return;
            try {
                send(Map.of("method", "summer/runtime/concurrencyChanged", "params", usage));
                concurrency = usage;
            } catch (IOException failure) { close(CloseStatus.SERVER_ERROR); }
        }

        void publish(Index next) {
            try {
                if (!next.equals(index)) {
                    send(Map.of("method", "summer/session/index", "params", next));
                    index = next;
                } else send(Map.of("method", "summer/heartbeat", "params", Map.of()));
            } catch (IOException failure) { close(CloseStatus.SERVER_ERROR); }
        }

        void update(Watch current) throws IOException {
            var update = execution.snapshot(owner, current.chat, current.turn, current.revision);
            if (update.idleSeconds() != null) return;
            require("GET", TURN + "/updates");
            Turn turn = update.turn();
            boolean done = turn == null || !"RUNNING".equals(turn.status());
            var data = new HashMap<String, Object>();
            data.put("token", current.token);
            data.put("threadId", current.chat);
            data.put("turnId", current.turn);
            data.put("revision", update.revision());
            data.put("contextUsage", update.contextUsage());
            String method = done ? "turn/completed" : "summer/turn/updated";
            if (!done && appendOnly(current.previous, turn)) {
                method = "item/agentMessage/delta";
                data.put("delta", turn.text().substring(current.previous.text().length()));
                data.put("seconds", turn.seconds());
            } else data.put("turn", turn);
            synchronized (this) {
                if (watch != current) return;
                send(Map.of("method", method, "params", data));
                watch = done ? null : new Watch(current.chat, current.turn, update.revision(), current.token, turn);
            }
        }
    }

    static boolean appendOnly(Turn old, Turn next) {
        return old != null && next.text().startsWith(old.text()) && Objects.equals(old.step(), next.step())
                && Objects.equals(old.steps(), next.steps()) && old.approvals().equals(next.approvals());
    }
}
