package com.abluepoint.summer.sample.development;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.security.core.Authentication;
import tools.jackson.databind.JsonNode;

/** Shared request and result validation for file-host transports. */
public abstract class RuntimeProjectFileOperations implements ProjectFiles {
    private static final int MAX_ADD = 8 * 1024 * 1024;
    private static final int MAX_READ = 64 * 1024;

    protected abstract JsonNode exchange(ProjectRef project, Authentication actor, String operation,
                                         List<String> path, Map<String, ?> args) throws IOException;

    @Override
    public Project create(ProjectRef project, Authentication actor, String name) throws IOException {
        if (name == null || name.isBlank() || name.codePointCount(0, name.length()) > 100) {
            throw new FileFailure(ErrorCode.INVALID_REQUEST, "项目名称须为 1 至 100 个字符");
        }
        JsonNode value = exchange(project, actor, "create", List.of(), Map.of("name", name));
        return new Project(project, value.required("name").asString());
    }

    @Override
    public Project open(ProjectRef project, Authentication actor) throws IOException {
        JsonNode value = exchange(project, actor, "open", List.of(), Map.of());
        return new Project(project, value.required("name").asString());
    }

    @Override
    public List<Entry> list(ProjectRef project, Authentication actor, List<String> folder) throws IOException {
        var entries = new ArrayList<Entry>();
        exchange(project, actor, "list", checkedPath(folder, true), Map.of()).forEach(value -> entries.add(entry(value)));
        return List.copyOf(entries);
    }

    @Override
    public Entry addFile(ProjectRef project, Authentication actor, List<String> path, byte[] content) throws IOException {
        if (content == null || content.length > MAX_ADD) throw new FileFailure(ErrorCode.INVALID_REQUEST, "文件超过 8 MiB 添加上限");
        return entry(exchange(project, actor, "add", checkedPath(path, false), Map.of("content", content)));
    }

    @Override
    public Preview preview(ProjectRef project, Authentication actor, List<String> path) throws IOException {
        JsonNode value = exchange(project, actor, "preview", checkedPath(path, false), Map.of());
        return new Preview(entry(value), value.has("text") ? value.path("text").asString() : null,
                value.path("truncated").asBoolean());
    }

    @Override
    public ReadResult read(ProjectRef project, Authentication actor, List<String> path, long offset, int maxBytes)
            throws IOException {
        if (offset < 0 || maxBytes <= 0 || maxBytes > MAX_READ) {
            throw new FileFailure(ErrorCode.INVALID_REQUEST, "读取窗口无效");
        }
        JsonNode value = exchange(project, actor, "read", checkedPath(path, false),
                Map.of("offset", offset, "maxBytes", maxBytes));
        return new ReadResult(entry(value), offset, value.required("content").binaryValue(), value.path("more").asBoolean());
    }

    private static List<String> checkedPath(List<String> path, boolean allowEmpty) throws FileFailure {
        if (path == null || path.size() > 32 || !allowEmpty && path.isEmpty() || path.stream().anyMatch(part ->
                part == null || part.isEmpty() || part.length() > 255 || part.startsWith(".") || part.indexOf('/') >= 0 || part.indexOf('\\') >= 0
                        || part.codePoints().anyMatch(Character::isISOControl))) {
            throw new FileFailure(ErrorCode.INVALID_REQUEST, "项目相对路径无效");
        }
        return List.copyOf(path);
    }

    private static Entry entry(JsonNode value) {
        return new Entry(value.required("name").asString(), value.required("directory").asBoolean(),
                value.required("size").asLong(), value.required("modified").asLong());
    }
}
