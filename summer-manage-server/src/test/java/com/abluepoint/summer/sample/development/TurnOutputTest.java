package com.abluepoint.summer.sample.development;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.security.DigestOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

class TurnOutputTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final CodexQueries rpc = mock(CodexQueries.class);
    private final UUID thread = UUID.randomUUID();
    private final UUID turn = UUID.randomUUID();
    private final String name = "图解 讲稿(2).zip";
    private final String id = "file-" + DigestUtils.sha256Hex(name);
    private final int chunk = 768 * 1024;

    @Test void readsOnlyAnImageBoundToThisThreadAndMessage(@TempDir Path folder) throws Exception {
        var root = folder.toRealPath();
        var home = root.resolve("codex");
        var images = Files.createDirectories(home.resolve("summer-input-images").resolve(thread.toString()).resolve("turn-a"));
        var photo = Files.write(images.resolve("0.jpg"), new byte[]{-1, -40, -1, 42});
        var message = Map.of("type", "userMessage", "id", "item", "content", List.of(
                Map.of("type", "text", "text", "查看"), Map.of("type", "localImage", "path", photo.toString())));
        var row = Map.of("id", turn.toString(), "startedAt", Instant.now().getEpochSecond(),
                "status", "completed", "items", List.of(message));
        when(rpc.call(eq("thread/turns/list"), anyMap())).thenReturn(json.valueToTree(Map.of("data", List.of(row))));
        String ref = "input-" + DigestUtils.sha256Hex("item:image:1");
        var received = new ByteArrayOutputStream();
        TurnOutput.download(rpc, thread, turn, ref, root, home, (n, size) -> received);
        assertThat(received.toByteArray()).isEqualTo(Files.readAllBytes(photo));
        assertThatThrownBy(() -> TurnOutput.download(rpc, UUID.randomUUID(), turn, ref, root, home,
                (n, size) -> fail("another thread"))).isInstanceOf(ResponseStatusException.class);
    }

    @Test void downloadsLocalFileByTurnWithoutSupplyingAPath(@TempDir Path folder) throws Exception {
        var root = folder.toRealPath();
        var path = Files.write(root.resolve(name), new byte[chunk + 5]);
        long now = Instant.now().getEpochSecond();
        var row = Map.of("id", turn.toString(), "startedAt", now - 1, "completedAt", now + 1,
                "status", "completed", "items", List.of(Map.of("type", "agentMessage", "text", "[打包下载](<" + name + ">)")));
        when(rpc.call(eq("thread/turns/list"), anyMap())).thenReturn(json.valueToTree(Map.of("data", List.of(row))));
        var received = new ByteArrayOutputStream();
        TurnOutput.download(rpc, thread, turn, id, root, (filename, length) -> {
            assertThat(filename).isEqualTo(name);
            assertThat(length).isEqualTo(chunk + 5);
            return received;
        });
        assertThat(received.toByteArray()).isEqualTo(Files.readAllBytes(path));
        Files.delete(path);
        assertThatThrownBy(() -> TurnOutput.download(rpc, thread, turn, id, root, (n, s) -> received))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test void streamsTheExactLimitAndRejectsOneMoreByte(@TempDir Path folder) throws Exception {
        var root = folder.toRealPath();
        var file = root.resolve(name);
        int limit = 100 * 1024 * 1024;
        try (var source = new RandomAccessFile(file.toFile(), "rw")) {
            source.setLength(limit);
            source.seek(limit - 1);
            source.write(42);
        }
        long now = Instant.now().getEpochSecond();
        var row = Map.of("id", turn.toString(), "startedAt", now - 1, "completedAt", now + 60,
                "status", "completed", "items", List.of(Map.of("type", "agentMessage", "text", "[下载](<" + name + ">)")));
        when(rpc.call(eq("thread/turns/list"), anyMap())).thenReturn(json.valueToTree(Map.of("data", List.of(row))));
        var digest = DigestUtils.getSha256Digest();
        TurnOutput.download(rpc, thread, turn, id, root, (n, length) -> {
            assertThat(length).isEqualTo(limit);
            return new DigestOutputStream(OutputStream.nullOutputStream(), digest);
        });
        try (var input = Files.newInputStream(file)) {
            assertThat(digest.digest()).isEqualTo(DigestUtils.sha256(input));
        }
        Files.write(file, new byte[1], java.nio.file.StandardOpenOption.APPEND);
        assertThatThrownBy(() -> TurnOutput.download(rpc, thread, turn, id, root, (n, length) -> fail("no response")))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(413));
    }

    @Test void stopsRequestingChunksWhenTheClientCancelsOrTheRuntimeIsOffline() throws Exception {
        var first = json.valueToTree(Map.of("fileId", id, "turnId", turn.toString(), "name", name, "length", chunk + 1,
                "offset", 0, "chunk", Base64.getEncoder().encodeToString(new byte[chunk])));
        when(rpc.call(eq("summer/file/read"), anyMap())).thenReturn(first).thenThrow(new IOException("offline"));
        var closed = new OutputStream() {
            @Override public void write(int b) throws IOException { throw new IOException("cancelled"); }
        };
        assertThatThrownBy(() -> TurnOutput.download(rpc, thread, turn, id, null, (n, s) -> closed))
                .isInstanceOf(IOException.class).hasMessage("cancelled");
        assertThatThrownBy(() -> TurnOutput.download(rpc, thread, turn, id, null, (n, s) -> closed))
                .isInstanceOf(IOException.class).hasMessage("offline");
        verify(rpc, never()).call(eq("summer/file/next"), anyMap());
    }

    @Test void checksIdentityOffsetsAndExactContentLength() throws Exception {
        var first = json.valueToTree(Map.of("fileId", id, "turnId", turn.toString(), "name", name, "length", chunk + 3,
                "offset", 0, "chunk", Base64.getEncoder().encodeToString(new byte[chunk])));
        when(rpc.call(eq("summer/file/read"), anyMap())).thenReturn(json.valueToTree(Map.of("nextCursor", "earlier")), first);
        when(rpc.call("summer/file/next", Map.of("offset", chunk)))
                .thenReturn(json.valueToTree(Map.of("offset", chunk, "chunk", "YWJj")));
        var received = new ByteArrayOutputStream();
        TurnOutput.download(rpc, thread, turn, id, null, (n, s) -> received);
        verify(rpc).call("summer/file/read", Map.of("threadId", thread.toString(), "turnId", turn.toString(),
                "fileId", id, "cursor", "earlier"));
        assertThat(received.size()).isEqualTo(chunk + 3);
        assertThat(received.toByteArray()).endsWith((byte) 'a', (byte) 'b', (byte) 'c');
        assertThatThrownBy(() -> TurnOutput.download(rpc, thread, UUID.randomUUID(), id, null, (n, s) -> received))
                .isInstanceOf(ResponseStatusException.class);
        for (var invalid : List.of(Map.of("offset", 0, "chunk", "YWJj"), Map.of("offset", chunk, "chunk", "YQ=="))) {
            assertThatThrownBy(() -> TurnOutput.stream(first, offset -> json.valueToTree(invalid),
                    (n, s) -> OutputStream.nullOutputStream())).isInstanceOf(IOException.class);
        }
        assertThatThrownBy(() -> TurnOutput.stream(json.valueToTree(Map.of("tooLarge", true)), null, null))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(413));
    }
}
