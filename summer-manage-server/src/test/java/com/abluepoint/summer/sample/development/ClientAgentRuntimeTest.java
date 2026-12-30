package com.abluepoint.summer.sample.development;

import static com.abluepoint.summer.sample.development.AgentRuntime.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.json.JsonMapper;

class ClientAgentRuntimeTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final UUID id = UUID.randomUUID();
    private final UUID client = UUID.randomUUID();
    private final String cwd = "/work/demo";
    private final RemoteCodexChannel directory = new RemoteCodexChannel(UUID.randomUUID().toString(),
            "tenant", "alice", cwd, List.of(), List.of());

    private RunRequest request(Optional<SessionRef> session) {
        return new RunRequest(UUID.randomUUID(), Path.of(cwd), "web", "hello", session, Duration.ofSeconds(10));
    }

    @org.junit.jupiter.api.Test
    void deepSeekCredentialFailureIsFinalAndDoesNotExposeNativeDiagnostics() throws Exception {
        var provider = Provider.DEEPSEEK_HARNESS;
        var link = directory.addManaged(new ManagedRuntimeDirectory.ManagedAppServer(id.toString(), null, 0, cwd,
                "runtime", 1, 18000, "test", null, null, provider));
        var sub = link.subscribe(client, null);
        var runtime = directory.executor(id, provider, null);
        var result = runtime.execute(request(Optional.empty()), ignored -> {}, new Target(id, 1, true));
        var open = link.next(sub, 0);
        var start = link.next(sub, open.sequence());
        var channel = open.packet().channel();
        link.receive(new RemoteCodexChannel.Batch(client, sub.session(), start.sequence(), 1, List.of(
                packet(channel, Map.of("method", "summer/agent/session", "params", Map.of("sessionId", "native-id"))),
                packet(channel, Map.of("id", 1, "result", Map.of("status", "FAILED",
                        "failureCode", "AUTHENTICATION_FAILED", "message", "private-value"))))));
        var done = result.toCompletableFuture().get(3, TimeUnit.SECONDS);
        assertEquals(RunStatus.FAILED, done.status());
        var failure = done.failure().orElseThrow();
        assertEquals(FailureCode.AUTHENTICATION_FAILED, failure.code());
        assertTrue(failure.message().contains("ACP"));
        assertFalse(failure.message().contains("private-value"));
    }

    @ParameterizedTest
    @EnumSource(value = Provider.class, names = {"CLAUDE_AGENT_SDK", "DEEPSEEK_HARNESS"})
    void validatesNativeModelAndEffortAgainstTheCurrentBridgeBeforeSubmission(Provider provider) throws Exception {
        var link = directory.addManaged(new ManagedRuntimeDirectory.ManagedAppServer(id.toString(), null, 0, cwd,
                "runtime", 1, 18000, "test", null, null, provider));
        var sub = link.subscribe(client, null);
        var runtime = directory.executor(id, provider, null);
        assertTrue(runtime.capabilities().modelSelection());
        var loading = CompletableFuture.supplyAsync(runtime::models);
        var open = link.next(sub, 0);
        var query = link.next(sub, open.sequence());
        assertEquals("summer/agent/models", query.packet().frame().path("method").asString());
        String model = provider == Provider.DEEPSEEK_HARNESS ? "[\"local\",\"flash\"]" : "sonnet";
        var response = Map.of("defaultModel", model, "options", List.of(
                Map.of("model", model, "displayName", "Model", "efforts", List.of("high", "max"),
                        "defaultEffort", "high", "supportsFast", true),
                Map.of("model", "basic", "displayName", "Basic", "efforts", List.of())));
        link.receive(new RemoteCodexChannel.Batch(client, sub.session(), query.sequence(), 1,
                List.of(packet(open.packet().channel(), Map.of("id", 1, "result", response)))));
        var catalog = loading.get(3, TimeUnit.SECONDS);
        assertEquals(model, catalog.defaultModel());
        assertEquals("high", catalog.defaultEffort());
        assertFalse(catalog.options().getFirst().supportsFast());
        assertSame(catalog, runtime.models());
        var close = link.next(sub, query.sequence());
        for (String invalid : List.of("basic", "unknown")) {
            var request = new RunRequest(UUID.randomUUID(), Path.of(cwd), "web", "hello",
                    Optional.empty(), Duration.ofSeconds(10), invalid, "max");
            assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    () -> runtime.execute(request, ignored -> {}));
        }
        var request = new RunRequest(UUID.randomUUID(), Path.of(cwd), "web", "hello",
                Optional.empty(), Duration.ofSeconds(10), model, "max");
        var done = runtime.execute(request, ignored -> {});
        var run = link.next(sub, close.sequence());
        var start = link.next(sub, run.sequence());
        var params = start.packet().frame().path("params");
        assertEquals(model, params.path("model").asString());
        assertEquals("max", params.path("effort").asString());
        assertFalse(params.has("serviceTier"));
        link.invalidate(id.toString());
        assertEquals(RunStatus.UNKNOWN, done.toCompletableFuture().get(3, TimeUnit.SECONDS).status());
        assertEquals(ModelCatalog.EMPTY, runtime.models());
    }

    @ParameterizedTest
    @EnumSource(value = Provider.class, names = {"CLAUDE_AGENT_SDK", "DEEPSEEK_HARNESS"})
    void resolvesOnlyExplicitNativeProjectsFromTheBoundConnection(Provider provider) throws Exception {
        var link = directory.addManaged(new ManagedRuntimeDirectory.ManagedAppServer(id.toString(), null, 0, cwd,
                "runtime", 1, 18000, "test", null, null, provider));
        var sub = link.subscribe(client, null);
        var project = Path.of("/other/native-project");
        var allowed = CompletableFuture.supplyAsync(() -> link.permitsAgentDirectory(project));
        var open = link.next(sub, 0);
        var query = link.next(sub, open.sequence());
        assertEquals("summer/agent/projects", query.packet().frame().path("method").asString());
        assertTrue(query.packet().frame().path("params").isEmpty());
        link.receive(new RemoteCodexChannel.Batch(client, sub.session(), query.sequence(), 1, List.of(
                packet(open.packet().channel(), Map.of("id", 1, "result", Map.of("directories", List.of(project.toString())))))));
        assertTrue(allowed.get(3, TimeUnit.SECONDS));
        var close = link.next(sub, query.sequence());
        var denied = CompletableFuture.supplyAsync(() -> link.permitsAgentDirectory(project));
        open = link.next(sub, close.sequence());
        query = link.next(sub, open.sequence());
        link.receive(new RemoteCodexChannel.Batch(client, sub.session(), query.sequence(), 2, List.of(
                packet(open.packet().channel(), Map.of("id", 1, "result", Map.of("directories", List.of("/other")))))));
        assertFalse(denied.get(3, TimeUnit.SECONDS));
        assertFalse(link.permitsAgentDirectory(Path.of("/other/../private")));
        assertTrue(link.permitsAgentDirectory(Path.of(cwd)));
    }

    @ParameterizedTest
    @EnumSource(value = Provider.class, names = {"CLAUDE_AGENT_SDK", "DEEPSEEK_HARNESS"})
    void routesOnlyTheBoundProviderAndDefersCompletionUntilTheTerminalReply(Provider provider) throws Exception {
        var link = directory.addManaged(new ManagedRuntimeDirectory.ManagedAppServer(id.toString(), null, 0, cwd,
                "runtime", 1, 18000, "test", null, null, provider));
        var sub = link.subscribe(client, null);
        assertTrue(directory.onlineChoices("other", Set.of(id)).isEmpty());
        assertTrue(directory.onlineChoices("tenant", Set.of()).isEmpty());
        var option = directory.onlineChoices("tenant", Set.of(id)).getFirst();
        assertEquals(provider, option.provider());
        assertFalse(json.valueToTree(option).path("capabilities").path("desktopHistory").asBoolean(true));
        assertThrows(IllegalArgumentException.class, () -> directory.executor(id, Provider.CODEX_APP_SERVER, null));
        var runtime = directory.executor(id, provider, null);
        var target = new Target(id, 1, true);
        var first = request(Optional.empty());
        var events = new LinkedBlockingQueue<RunEvent>();
        var done = runtime.execute(first, events::add, target).toCompletableFuture();
        assertThrows(RejectedExecutionException.class, () -> runtime.execute(request(Optional.empty()), events::add, target));
        var open = link.next(sub, 0);
        var start = link.next(sub, open.sequence());
        var frame = start.packet().frame();
        assertEquals("summer/agent/run", frame.path("method").asString());
        assertTrue(frame.path("contextUsage").asBoolean());
        assertEquals(provider.name(), frame.path("params").path("provider").asString());
        assertTrue(frame.path("params").path("workspaceWrite").asBoolean());
        var approval = UUID.randomUUID();
        var ref = new SessionRef(provider, UUID.randomUUID().toString());
        var channel = open.packet().channel();
        link.receive(new RemoteCodexChannel.Batch(client, sub.session(), start.sequence(), 1, List.of(
                packet(channel, Map.of("method","summer/agent/session","params",Map.of("sessionId",ref.id()))),
                packet(channel, Map.of("method","summer/agent/contextUsage","params",Map.of("usedTokens",100,"windowTokens",0))),
                packet(channel, Map.of("method","summer/agent/contextUsage","params",Map.of("usedTokens",369000,"windowTokens",950000))),
                packet(channel, Map.of("method","summer/agent/text","params",Map.of("text","answer"))),
                packet(channel, Map.of("method","summer/agent/approval","id",approval,"params",Map.of("summary","edit note"))))));
        assertEquals(new SessionBound(ref), events.poll(3, TimeUnit.SECONDS).payload());
        assertEquals(new ContextUsage(369000, 950000), events.poll(3, TimeUnit.SECONDS).payload());
        assertInstanceOf(TextDelta.class, events.take().payload());
        assertInstanceOf(InteractionRequested.class, events.take().payload());
        assertFalse(done.isDone());
        var reply = runtime.respond(first.runId(), approval, ApprovalDecision.APPROVE_ONCE);
        var decision = link.next(sub, start.sequence());
        assertTrue(decision.packet().frame().path("result").path("allow").asBoolean());
        link.receive(new RemoteCodexChannel.Batch(client, sub.session(), decision.sequence(), 6, List.of(
                packet(channel, Map.of("id",1,"result",Map.of("status","SUCCEEDED"))))));
        assertEquals(ControlReceipt.ACCEPTED, reply.toCompletableFuture().get(3, TimeUnit.SECONDS));
        assertEquals(Optional.of("answer"), done.get(3, TimeUnit.SECONDS).finalText());
        assertEquals(0, runtime.concurrency());
        var close = link.next(sub, decision.sequence());
        var next = request(Optional.of(ref));
        var resumed = runtime.execute(next, events::add, target);
        var second = link.next(sub, close.sequence());
        var command = link.next(sub, second.sequence());
        assertEquals(ref.id(),command.packet().frame().path("params").path("sessionId").asString());
        runtime.interrupt(next.runId());
        var cancel = link.next(sub, command.sequence());
        assertEquals("summer/agent/interrupt",cancel.packet().frame().path("method").asString());
        link.invalidate(id.toString());
        assertEquals(RunStatus.UNKNOWN, resumed.toCompletableFuture().get(3, TimeUnit.SECONDS).status());
    }

    private RemoteCodexChannel.Packet packet(UUID channel, Map<String, ?> frame) {
        return new RemoteCodexChannel.Packet(channel, "frame", json.valueToTree(frame));
    }
}
