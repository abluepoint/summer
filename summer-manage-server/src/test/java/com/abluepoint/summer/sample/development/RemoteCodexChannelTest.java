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
    @Test void projectFilesUseTheAuthenticatedBridgeAndChunkLargeUploads() throws Exception {
        var runtime = UUID.randomUUID();
        var link = new RemoteCodexChannel(runtime.toString(), "tenant", "alice", "/work/demo", List.of(), List.of());
        var ref = new ProjectFiles.ProjectRef("tenant", runtime, UUID.randomUUID(), null,
                new ProjectFiles.Workspace("/work/demo", true, null));
        var client = UUID.randomUUID();
        var subscription = link.subscribe(client, null);
        assertTrue(link.projectFiles(ref, "key", "list", List.of(), Map.of()).isEmpty());
        link.setProjectFilesCredential(subscription, "key");
        assertTrue(link.projectFiles(ref, "rotated", "list", List.of(), Map.of()).isEmpty());
        var readOnly = new ProjectFiles.ProjectRef("tenant", runtime, ref.projectId(), null,
                new ProjectFiles.Workspace("/work/demo", false, null));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> link.projectFiles(readOnly, "key", "add", List.of("file"), Map.of("content", new byte[0])));
        var json = JsonMapper.builder().build();
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var result = pool.submit(() -> link.projectFiles(ref, "key", "add", List.of("file"),
                    Map.of("content", new byte[8 * 1024 * 1024])));
            var open = link.next(subscription, 0);
            assertEquals("open", open.packet().kind());
            long cursor = open.sequence();
            int offset = 0;
            for (int i = 1; i <= 3; i++) {
                var command = link.next(subscription, cursor);
                cursor = command.sequence();
                var frame = command.packet().frame();
                assertEquals(open.packet().channel(), command.packet().channel());
                var params = frame.path("params");
                Map<String, ?> reply;
                if (i < 3) {
                    assertEquals("summer/projectFiles/chunk", frame.path("method").asString());
                    assertEquals(offset, params.path("offset").asInt());
                    offset += params.path("data").asString().length();
                    reply = Map.of("offset", offset);
                } else {
                    assertEquals("summer/projectFiles", frame.path("method").asString());
                    assertEquals("/work/demo", params.path("directory").asString());
                    assertEquals(offset, params.path("args").path("offset").asInt());
                    assertEquals(11184812, offset + params.path("args").path("content").asString().length());
                    reply = Map.of("value", Map.of("name", "file"));
                }
                var packet = new RemoteCodexChannel.Packet(open.packet().channel(), "frame",
                        json.valueToTree(Map.of("id", i, "result", reply)));
                link.receive(new RemoteCodexChannel.Batch(client, subscription.session(), cursor, i, List.of(packet)));
            }
            assertEquals("file", result.get(2, java.util.concurrent.TimeUnit.SECONDS).orElseThrow()
                    .path("value").path("name").asString());
        }
        link.invalidate(runtime.toString());
        assertTrue(link.projectFiles(ref, "key", "list", List.of(), Map.of()).isEmpty());
    }

    @Test void wireCloseOnlyFailsItsOwnChannelAndStillAcknowledgesTheBatch() throws Exception {
        var link = new RemoteCodexChannel(UUID.randomUUID().toString(), "tenant", "alice", "/Users/a/work", List.of(), List.of());
        var client = UUID.randomUUID();
        var subscription = link.subscribe(client, null);
        var faults = new ArrayList<AgentRuntime.FailureCode>();
        var frames = new ArrayList<JsonNode>();
        var json = JsonMapper.builder().build();
        try (var query = link.open(value -> fail(), faults::add);
             var run = link.open(frames::add, code -> fail())) {
            var first = link.next(subscription, 0);
            var second = link.next(subscription, first.sequence());
            var wire = """
                    {"client":"%s","session":"%s","commandAck":2,"firstSequence":1,"packets":[
                      {"channel":"%s","kind":"closed","frame":null},
                      {"channel":"%s","kind":"frame","frame":{"id":7}}]}
                    """.formatted(client, subscription.session(), first.packet().channel(), second.packet().channel());
            var batch = json.treeToValue(json.readTree(wire), RemoteCodexChannel.Batch.class);
            assertEquals(2, link.receive(batch));
            assertEquals(2, link.receive(batch));
            assertEquals(List.of(AgentRuntime.FailureCode.CONNECTION_LOST), faults);
            assertEquals(List.of(json.readTree("{\"id\":7}")), frames);
            assertTrue(run.send(Map.of("id", 8), null));
            assertFalse(query.send(Map.of("id", 9), null));
            assertThrows(IllegalArgumentException.class, () -> link.receive(json.treeToValue(
                    json.readTree(wire.replace("\"frame\":null", "\"frame\":{}")), RemoteCodexChannel.Batch.class)));
        }
    }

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
