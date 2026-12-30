package com.abluepoint.summer.sample.development;

import static com.abluepoint.summer.sample.development.AgentRuntime.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

class RuntimeRateLimitsTest {
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void codexUsesDurationsAndPreservesZeroWithoutDuplicatingTheLegacyBucket() {
        var limits = RuntimeRateLimits.codex(json.readTree("""
                {"accountId":"private","rateLimits":{"limitId":"codex","planType":"prolite",
                    "primary":{"usedPercent":12,"windowDurationMins":10080},"credits":{"balance":"0"}},
                 "rateLimitsByLimitId":{
                    "codex":{"primary":{"usedPercent":11,"windowDurationMins":10080,"resetsAt":1900000000},
                             "secondary":{"usedPercent":100,"windowDurationMins":300}},
                    "speed":{"limitName":"Speed","primary":{"usedPercent":0,"windowDurationMins":90}}},
                 "rateLimitResetCredits":{"availableCount":2,"credits":[{"id":"private"}]}}
                """));
        assertThat(limits.planType()).isEqualTo("prolite");
        assertThat(limits.windows()).containsExactly(new RateWindow(null, 10080L, 89, 1900000000L),
                new RateWindow(null, 300L, 0, null), new RateWindow("Speed", 90L, 100, null));
        assertThat(limits.balance()).isEqualTo("0");
        assertThat(limits.availableResets()).isEqualTo(2);
        assertThat(json.writeValueAsString(limits)).doesNotContain("private");
    }

    @Test
    void singleWeeklyQuotaIsNotAssumedToBeFiveHoursAndUnknownUsageIsNotZero() {
        var limits = RuntimeRateLimits.codex(json.readTree("""
                {"rateLimits":{"primary":{"usedPercent":12,"windowDurationMins":10080},
                    "secondary":{"windowDurationMins":300},"credits":{"unlimited":true}}}
                """));
        assertThat(limits.windows()).containsExactly(new RateWindow(null, 10080L, 88, null));
        assertThat(limits.unlimited()).isTrue();
        assertThat(limits.balance()).isNull();
        assertThat(RuntimeRateLimits.codex(json.readTree("""
                {"rateLimits":{"primary":{"usedPercent":-1},"secondary":{"usedPercent":"0"},"credits":{"balance":"invalid"}},
                 "rateLimitsByLimitId":{"bad":{"primary":{"usedPercent":101}}}}
                """))).isEqualTo(RateLimits.EMPTY);
    }

    @Test
    void claudePercentagesAreNotFractionsAndIsoResetTimesBecomeEpochSeconds() {
        var limits = RuntimeRateLimits.claude(json.readTree("""
                {"planType":"max","windows":[
                  {"usedPercent":0.5,"windowDurationMins":300,"resetsAt":"2027-01-04T09:00:00+08:00"},
                  {"usedPercent":6,"windowDurationMins":10080,"name":"Opus","resetsAt":"invalid"},
                  {"usedPercent":null,"windowDurationMins":300}]}
                """));
        assertThat(limits.windows()).containsExactly(
                new RateWindow(null, 300L, 99.5, Instant.parse("2027-01-04T01:00:00Z").getEpochSecond()),
                new RateWindow("Opus", 10080L, 94, null));
    }

    @Test
    void queriesAreBoundToOneConnectionAndDoNotStartTurnsOrUseStaleResponses() throws Exception {
        var reader = new RuntimeRateLimits();
        var calls = new ArrayList<String>();
        CodexConnection.Open open = (receive, fault) -> new CodexConnection() {
            @Override public boolean send(Object message, CompletableFuture<ControlReceipt> receipt) {
                var frame = json.valueToTree(message);
                String method = frame.path("method").asString();
                calls.add(method);
                if (method.equals("account/rateLimits/read"))
                    assertThat(frame.path("params")).isEqualTo(json.readTree("{\"excludeResetCreditDetails\":true}"));
                if (frame.has("id")) receive.accept(json.valueToTree(Map.of("id", frame.path("id"),
                        "result", Map.of("rateLimits", Map.of("primary", Map.of("usedPercent", 42))))));
                return true;
            }
            @Override public void close() {}
        };
        UUID connection = UUID.randomUUID();
        var limits = reader.read(open, Provider.CODEX_APP_SERVER, connection);
        assertThat(limits.windows()).containsExactly(new RateWindow(null, null, 58, null));
        assertThat(reader.read(open, Provider.CODEX_APP_SERVER, connection)).isSameAs(limits);
        assertThat(calls).containsExactly("initialize", "initialized", "account/rateLimits/read");
        assertThatThrownBy(() -> reader.read((receive, fault) -> { throw new IOException(); },
                Provider.CODEX_APP_SERVER, UUID.randomUUID())).isInstanceOf(IOException.class);
        calls.clear();
        reader.read(open, Provider.CLAUDE_AGENT_SDK, UUID.randomUUID());
        reader.read(open, Provider.DEEPSEEK_HARNESS, UUID.randomUUID());
        assertThat(calls).containsExactly("summer/agent/rateLimits");
    }

    @Test
    void cachedDataCannotMaskAResetOrAConnectionReplacement() throws Exception {
        var runtimeId = UUID.randomUUID();
        var link = new RemoteCodexChannel(runtimeId.toString(), "tenant", "alice", "/work/demo", List.of(), List.of());
        var client = UUID.randomUUID();
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            // Use two different replies on the same logical channel to check the reset boundary.
            for (int probe = 0; probe < 3; probe++) {
                if (probe == 2) link.invalidate(runtimeId.toString());
                var subscription = link.subscribe(client, null);
                var result = pool.submit(link::rateLimits);
                var open = link.next(subscription, subscription.cursor());
                if ("close".equals(open.packet().kind())) open = link.next(subscription, open.sequence());
                assertThat(open.packet().kind()).isEqualTo("open");
                var init = link.next(subscription, open.sequence());
                assertThat(init.packet().frame().path("method").asString()).isEqualTo("initialize");
                long sequence = probe == 1 ? 3 : 1;
                var ready = new RemoteCodexChannel.Packet(open.packet().channel(), "frame",
                        json.valueToTree(Map.of("id", 1, "result", Map.of())));
                link.receive(new RemoteCodexChannel.Batch(client, subscription.session(), init.sequence(), sequence, List.of(ready)));
                var initialized = link.next(subscription, init.sequence());
                var read = link.next(subscription, initialized.sequence());
                assertThat(read.packet().frame().path("method").asString()).isEqualTo("account/rateLimits/read");
                long reset = Instant.now().plusSeconds(probe == 0 ? -1 : 600).getEpochSecond();
                var window = Map.of("usedPercent", 50 + probe, "windowDurationMins", 300, "resetsAt", reset);
                var reply = new RemoteCodexChannel.Packet(open.packet().channel(), "frame",
                        json.valueToTree(Map.of("id", 2, "result", Map.of("rateLimits", Map.of("primary", window)))));
                link.receive(new RemoteCodexChannel.Batch(client, subscription.session(), read.sequence(), sequence + 1, List.of(reply)));
                var limits = result.get(3, java.util.concurrent.TimeUnit.SECONDS);
                assertThat(limits.windows()).containsExactly(new RateWindow(null, 300L, 50 - probe, reset));
                if (probe != 0) assertThat(link.rateLimits()).isSameAs(limits);
            }
        }
    }

    @Test
    void readsOnlyTheChosenRuntimeAndChecksTenantAndGrantsBeforeAndAfterIo() throws Exception {
        var runtime = mock(CodexAppServerRuntime.class);
        var directory = mock(ExecutionRuntimeDirectory.class);
        var nativeRuntime = mock(ClientAgentRuntime.class);
        var owner = new AgentExecutionSessions.Owner("tenant", "alice");
        var id = UUID.randomUUID();
        var option = new ExecutionRuntimeDirectory.Option(id, "Claude", "/work", 2, null, null, Provider.CLAUDE_AGENT_SDK);
        when(directory.configured()).thenReturn(true);
        when(directory.authorized(eq("tenant"), anyString())).thenReturn(Set.of(id));
        when(directory.choices(eq("tenant"), anyString())).thenReturn(List.of(option));
        when(directory.executor(id, option.provider(), runtime)).thenReturn(nativeRuntime);
        var limits = new RateLimits("max", List.of(new RateWindow(null, 300L, 56, null)), "19", false, 1);
        when(nativeRuntime.rateLimits(id)).thenReturn(limits);
        var sessions = new AgentExecutionSessions("tenant", Path.of("/work"), runtime, true, "alice",
                mock(CodexDesktopHistory.class), directory);
        assertThatThrownBy(() -> sessions.rateLimits(owner, null)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> sessions.rateLimits(owner, UUID.randomUUID())).hasMessageContaining("403");
        assertThatThrownBy(() -> sessions.rateLimits(new AgentExecutionSessions.Owner("other", "alice"), id))
                .hasMessageContaining("404");
        verifyNoInteractions(runtime, nativeRuntime);
        assertThat(sessions.rateLimits(owner, id)).isEqualTo(limits);
        assertThat(sessions.rateLimits(new AgentExecutionSessions.Owner("tenant", "bob"), id))
                .isEqualTo(new RateLimits(null, limits.windows(), null, false, null));
        when(directory.authorized("tenant", "alice")).thenReturn(Set.of(id)).thenReturn(Set.of());
        assertThatThrownBy(() -> sessions.rateLimits(owner, id)).hasMessageContaining("403");
        verify(nativeRuntime, times(3)).rateLimits(id);
        verifyNoInteractions(runtime);
    }
}
