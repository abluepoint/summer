package com.abluepoint.summer.sample.development;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A single authorized turn output. Image requests never supply a filesystem path. */
record GeneratedImage(String format, byte[] bytes) {
    static final int MAX_FRAME = 16 * 1024 * 1024;

    static boolean isScreenshot(String id) {
        return id.matches("shot-[0-9a-f]{64}");
    }

    static GeneratedImage screenshot(CodexQueries rpc, UUID thread, UUID turn, String id, Path localRoot)
            throws IOException, InterruptedException {
        var query = new HashMap<String, Object>();
        query.put("threadId", thread.toString());
        if (localRoot == null) {
            query.put("turnId", turn.toString());
            query.put("imageId", id);
        } else {
            query.put("itemsView", "summary");
            query.put("limit", 10);
            query.put("sortDirection", "desc");
        }
        var cursors = new HashSet<String>();
        while (true) {
            var page = rpc.call(localRoot == null ? "summer/image/screenshot" : "thread/turns/list", Map.copyOf(query));
            if (localRoot == null) {
                if (turn.toString().equals(page.path("turnId").asString("")) && id.equals(page.path("imageId").asString("")))
                    return decode(rpc, page, page.path("chunk").asString(""));
            } else {
                for (var row : page.path("data")) {
                    if (turn.toString().equals(row.path("id").asString("")))
                        return localScreenshot(localRoot, row, id);
                }
            }
            String cursor = page.path("nextCursor").asString("");
            if (cursor.isEmpty()) throw missingScreenshot();
            if (!cursors.add(cursor)) throw new IOException("Repeated turn cursor");
            query.put("cursor", cursor);
        }
    }

    private static ResponseStatusException missingScreenshot() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "该轮截图不存在、已变更或不在会话工作目录内");
    }

    private static GeneratedImage localScreenshot(Path root, JsonNode turn, String id) throws IOException {
        // Run the exact same descriptor-relative reader as the remote connector.
        String script;
        try (var resource = GeneratedImage.class.getResourceAsStream("/development/turn_images.py")) {
            if (resource == null) throw new IOException("Missing screenshot reader");
            script = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        }
        var worker = new ProcessBuilder("python3", "-I", "-c", script)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try (var output = worker.getInputStream()) {
            try (var input = worker.getOutputStream()) {
                JsonMapper.builder().build().writeValue(input, Map.of("root", root.toString(), "turn", turn, "imageId", id));
            }
            byte[] bytes = output.readNBytes(MAX_FRAME * 3 / 4 + 1);
            String format = TurnAttachments.imageFormat(bytes);
            if (format == null || bytes.length > MAX_FRAME * 3 / 4) throw missingScreenshot();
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
