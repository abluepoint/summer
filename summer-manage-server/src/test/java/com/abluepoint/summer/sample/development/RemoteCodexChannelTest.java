package com.abluepoint.summer.sample.development;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RemoteCodexChannelTest {
    @Test void replaysUnacknowledgedCommandsAndAppliesRetriedEventsOnce() throws Exception {
        var runtime = UUID.randomUUID().toString();
        var channel = new RemoteCodexChannel(runtime, "ent-demo", "operator", "/Users/a/work", List.of(), List.of());
        assertTrue(channel.accepts("ent-demo", runtime));
        assertFalse(channel.accepts("other-tenant", runtime));
        assertFalse(channel.accepts("ent-demo", UUID.randomUUID().toString()));
        var responses = new ArrayList<JsonNode>();
        var faults = new ArrayList<AgentRuntime.FailureCode>();
        assertThrows(IOException.class, () -> channel.open(responses::add, faults::add));
        var client = UUID.randomUUID();
        var original = channel.subscribe(client, null);
        var connection = channel.open(responses::add, faults::add);
        var receipt = new CompletableFuture<AgentRuntime.ControlReceipt>();
        assertTrue(connection.send(Map.of("method", "turn/start", "id", 1), receipt));
        var open = channel.next(original, original.cursor());
        var start = channel.next(original, open.sequence());
        assertEquals("open", open.packet().kind());
        assertEquals("turn/start", start.packet().frame().path("method").asString());
        assertFalse(receipt.isDone());

        var resumed = channel.subscribe(client, original.session());
        assertFalse(channel.current(original));
        assertEquals(open, channel.next(resumed, resumed.cursor()));
        assertEquals(start, channel.next(resumed, open.sequence()));
        assertThrows(IOException.class, () -> channel.subscribe(UUID.randomUUID(), original.session()));

        var frame = JsonMapper.builder().build().readTree("{\"id\":1,\"result\":{}}");
        var response = new RemoteCodexChannel.Packet(open.packet().channel(), "frame", frame);
        var batch = new RemoteCodexChannel.Batch(client, resumed.session(), start.sequence(), 1, List.of(response));
        assertEquals(1, channel.receive(batch));
        assertEquals(1, channel.receive(batch));
        assertEquals(List.of(frame), responses);
        assertEquals(AgentRuntime.ControlReceipt.ACCEPTED, receipt.join());

        var afterAck = channel.subscribe(client, original.session());
        assertEquals(start.sequence(), afterAck.cursor());
        channel.invalidate(runtime);
        assertEquals(List.of(AgentRuntime.FailureCode.CONNECTION_LOST), faults);
        assertFalse(channel.current(afterAck));
        assertThrows(IOException.class, () -> channel.subscribe(client, original.session()));
        assertThrows(IOException.class, () -> channel.receive(batch));
        assertFalse(connection.send(frame, null));
    }
}
