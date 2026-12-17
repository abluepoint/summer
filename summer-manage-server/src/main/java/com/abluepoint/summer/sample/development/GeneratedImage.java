package com.abluepoint.summer.sample.development;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

/** A single authorized turn output. Image requests never supply a filesystem path. */
record GeneratedImage(String format, byte[] bytes) {
    static final int MAX_FRAME = 16 * 1024 * 1024;

    static boolean isScreenshot(String id) {
        return id.matches("shot-[0-9a-f]{64}");
    }

    static GeneratedImage screenshot(CodexQueries rpc, UUID thread, UUID turn, String id, Path localRoot)
            throws IOException, InterruptedException {
        var result = TurnOutput.IMAGE.find(rpc, thread, turn, id, localRoot);
        if (localRoot == null) return decode(rpc, result, result.path("chunk").asString(""));
        var worker = TurnOutput.IMAGE.localReader(localRoot, result, id);
        try (var output = worker.getInputStream()) {
            byte[] bytes = output.readNBytes(MAX_FRAME * 3 / 4 + 1);
            String format = TurnAttachments.imageFormat(bytes);
            if (format == null || bytes.length > MAX_FRAME * 3 / 4) throw TurnOutput.IMAGE.missing();
            return new GeneratedImage(format, bytes);
        } finally {
            worker.destroy();
        }
    }

    static GeneratedImage read(CodexQueries rpc, UUID thread, UUID turn, String id)
            throws IOException, InterruptedException {
        var result = rpc.call("thread/items/read", Map.of("threadId", thread.toString(),
                "turnId", turn.toString(), "itemIds", List.of(id)));
        var entries = result.path("data");
        var entry = entries.path(0);
        var item = entry.path("item");
        if (!entries.isArray() || entries.size() != 1 || !turn.toString().equals(entry.path("turnId").asString(""))
                || !id.equals(item.path("id").asString("")) || !"imageGeneration".equals(item.path("type").asString(""))
                || !"completed".equals(item.path("status").asString("")) || !item.path("result").isString())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "该轮生成的图片不存在或已不可用");

        return decode(rpc, result, item.get("result").asString());
    }

    // Local Codex returns a single result. The remote bridge keeps continuations on this RPC channel.
    private static GeneratedImage decode(CodexQueries rpc, JsonNode result, String first)
            throws IOException, InterruptedException {
        int length = result.path("length").asInt(first.length());
        if (first.isEmpty() || first.length() > length || length > MAX_FRAME) throw new IOException("Invalid image size");
        var data = new StringBuilder(length).append(first);
        while (data.length() < length) {
            String chunk = rpc.call("summer/image/next", Map.of("offset", data.length())).path("chunk").asString("");
            if (chunk.isEmpty() || chunk.length() > length - data.length()) throw new IOException("Invalid image chunk");
            data.append(chunk);
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(data.toString());
            String format = TurnAttachments.imageFormat(bytes);
            if (format != null) return new GeneratedImage(format, bytes);
        } catch (IllegalArgumentException invalid) {
            // Do not pass malformed data or decoder diagnostics through the API.
        }
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "运行时返回的图片格式无效");
    }
}
