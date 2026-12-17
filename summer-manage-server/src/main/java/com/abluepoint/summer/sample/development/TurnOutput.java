package com.abluepoint.summer.sample.development;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Only Codex supplies the published links and the time window for a turn. */
enum TurnOutput {
    IMAGE("imageId", "summer/image/screenshot", "截图"),
    FILE("fileId", "summer/file/read", "文件");

    private static final int MAX_BYTES = 100 * 1024 * 1024;
    private static final int CHUNK_BYTES = 768 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final String idKey;
    private final String method;
    private final String kind;

    TurnOutput(String idKey, String method, String kind) {
        this.idKey = idKey;
        this.method = method;
        this.kind = kind;
    }

    JsonNode find(CodexQueries rpc, UUID thread, UUID turn, String id, Path localRoot)
            throws IOException, InterruptedException {
        var query = new HashMap<String, Object>();
        query.put("threadId", thread.toString());
        if (localRoot == null) {
            query.put("turnId", turn.toString());
            query.put(idKey, id);
        } else {
            query.put("itemsView", "summary");
            query.put("limit", 10);
            query.put("sortDirection", "desc");
        }
        var cursors = new HashSet<String>();
        while (true) {
            var page = rpc.call(localRoot == null ? method : "thread/turns/list", Map.copyOf(query));
            if (localRoot == null) {
                if (turn.toString().equals(page.path("turnId").asString("")) && id.equals(page.path(idKey).asString("")))
                    return page;
            } else {
                for (var row : page.path("data")) {
                    if (turn.toString().equals(row.path("id").asString("")))
                        return row;
                }
            }
            String cursor = page.path("nextCursor").asString("");
            if (cursor.isEmpty()) throw missing();
            if (!cursors.add(cursor)) throw new IOException("Repeated turn cursor");
            query.put("cursor", cursor);
        }
    }

    ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "该轮" + kind + "不存在、已变更或不在会话工作目录内");
    }

    Process localReader(Path root, JsonNode turn, String id) throws IOException {
        // Run the exact same descriptor-relative reader as the remote connector.
        String script;
        try (var resource = TurnOutput.class.getResourceAsStream("/development/turn_images.py")) {
            if (resource == null) throw new IOException("Missing turn output reader");
            script = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        }
        var worker = new ProcessBuilder("python3", "-I", "-c", script)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        worker.onExit().orTimeout(10, TimeUnit.MINUTES).exceptionally(error -> worker.destroyForcibly());
        try (var input = worker.getOutputStream()) {
            JSON.writeValue(input, Map.of("root", root.toString(), "turn", turn, idKey, id));
            return worker;
        } catch (IOException | RuntimeException failure) {
            worker.destroyForcibly();
            throw failure;
        }
    }

    @FunctionalInterface
    interface Destination {
        OutputStream open(String name, int length) throws IOException;
    }

    @FunctionalInterface
    interface NextChunk {
        JsonNode read(int offset) throws IOException, InterruptedException;
    }

    static void download(CodexQueries rpc, UUID thread, UUID turn, String id, Path localRoot, Destination destination)
            throws IOException, InterruptedException {
        var result = FILE.find(rpc, thread, turn, id, localRoot);
        if (localRoot == null) {
            stream(result, offset -> rpc.call("summer/file/next", Map.of("offset", offset)), destination);
            return;
        }
        var worker = FILE.localReader(localRoot, result, id);
        try (var reader = worker.inputReader(StandardCharsets.UTF_8)) {
            NextChunk frames = offset -> {
                String line = reader.readLine();
                if (line == null) throw new IOException("Truncated file");
                return JSON.readTree(line);
            };
            stream(frames.read(0), frames, destination);
        } finally {
            worker.destroyForcibly();
        }
    }

    static void stream(JsonNode part, NextChunk next, Destination destination)
            throws IOException, InterruptedException {
        int length = part.path("length").asInt(-1);
        if (part.path("tooLarge").asBoolean(false) || length > MAX_BYTES)
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "文件超过 100 MiB 下载上限");
        String name = part.path("name").asString("");
        if (length <= 0 || name.isBlank() || name.startsWith(".") || name.contains("/") || name.contains("\\")
                || name.codePoints().anyMatch(Character::isISOControl)) throw FILE.missing();

        OutputStream out = null;
        for (int offset = 0; offset < length;) {
            if (offset != 0) part = next.read(offset);
            String chunk = part.path("chunk").asString("");
            int expected = Math.min(CHUNK_BYTES, length - offset);
            if (part.path("offset").asInt(-1) != offset || chunk.length() != (expected + 2) / 3 * 4)
                throw new IOException("Unexpected file chunk");
            byte[] bytes;
            try {
                bytes = Base64.getDecoder().decode(chunk);
            } catch (IllegalArgumentException invalid) {
                throw new IOException("Invalid file encoding");
            }
            if (bytes.length != expected) throw new IOException("Truncated file chunk");
            if (offset == 0) out = destination.open(name, length);
            out.write(bytes);
            out.flush();
            offset += bytes.length;
        }
    }
}
