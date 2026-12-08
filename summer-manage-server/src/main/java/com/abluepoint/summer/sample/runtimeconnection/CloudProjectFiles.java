package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.sample.development.ProjectFiles.ErrorCode;
import com.abluepoint.summer.sample.development.ProjectFiles.FileFailure;
import com.abluepoint.summer.sample.development.ProjectFiles.ProjectRef;
import com.abluepoint.summer.sample.storage.FileStorageService;
import com.abluepoint.summer.sample.storage.FileStorageService.Repository;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
class CloudProjectFiles {
    private static final String PREFIX = "summer-project-files";
    private static final String MANIFEST = ".summer-project.json";
    private static final int MAX_PREVIEW = 64 * 1024;
    private static final int MAX_ENTRIES = 5000;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            "txt", "md", "java", "kt", "py", "js", "ts", "tsx", "jsx", "json", "yaml", "yml", "xml",
            "html", "css", "csv", "tsv", "sql", "properties", "toml", "go", "rs", "rb", "sh", "log");

    private final FileStorageService files;
    CloudProjectFiles(FileStorageService files) {
        this.files = files;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    JsonNode execute(ProjectRef project, String repositoryId, String operation, List<String> path, Map<String, ?> args)
            throws IOException {
        try {
            var repository = files.sharedRepository(repositoryId);
            var folders = List.of(PREFIX, project.enterpriseId(), project.runtimeId().toString(),
                    project.projectId().toString());
            String root = String.join("/", folders);
            if (path.stream().anyMatch(part -> part.isBlank() || part.indexOf(':') >= 0)
                    || under(root, path).getBytes(StandardCharsets.UTF_8).length > 1024) {
                throw failure(ErrorCode.INVALID_REQUEST);
            }
            if ("create".equals(operation)) {
                return create(repository, folders, project, ((String) args.get("name")).strip());
            }
            JsonNode saved = manifest(repository, root, project);
            return switch (operation) {
                case "open" -> saved;
                case "list" -> entries(repository, under(root, path));
                case "add" -> add(repository, root, path, (byte[]) args.get("content"));
                case "preview" -> preview(repository, root, path);
                case "read" -> read(repository, root, path, (Long) args.get("offset"), (Integer) args.get("maxBytes"));
                default -> throw new FileFailure(ErrorCode.INVALID_REQUEST, "不支持此项目操作");
            };
        } catch (FileFailure failure) {
            throw failure;
        } catch (FileStorageService.Failure storageFailure) {
            throw failure(switch (storageFailure.code()) {
                case INVALID_REQUEST -> ErrorCode.INVALID_REQUEST;
                case NOT_FOUND -> ErrorCode.NOT_FOUND;
                case CONFLICT -> ErrorCode.CONFLICT;
                case REFUSED -> ErrorCode.REFUSED;
                case IO_ERROR -> ErrorCode.IO_ERROR;
            });
        } catch (IOException unavailable) {
            throw failure(ErrorCode.IO_ERROR);
        }
    }

    private JsonNode create(Repository repository, List<String> folders, ProjectRef project, String name) throws IOException {
        if (name.codePoints().anyMatch(Character::isISOControl)) {
            throw new FileFailure(ErrorCode.INVALID_REQUEST, "项目名称无效");
        }
        String folder = ensureFolders(repository, "", folders);
        var manifest = JSON.createObjectNode().put("name", name).put("enterprise", project.enterpriseId())
                .put("runtime", project.runtimeId().toString()).put("project", project.projectId().toString());
        upload(repository, folder, MANIFEST, JSON.writeValueAsBytes(manifest));
        return manifest;
    }

    private JsonNode manifest(Repository repository, String root, ProjectRef project) throws IOException {
        try (var input = repository.read(root + "/" + MANIFEST)) {
            byte[] body = input.readNBytes(4097);
            if (body.length > 4096) throw failure(ErrorCode.REFUSED);
            JsonNode value = JSON.readTree(body);
            if (value == null || !value.isObject() || !project.enterpriseId().equals(value.path("enterprise").asString())
                    || !project.runtimeId().toString().equals(value.path("runtime").asString())
                    || !project.projectId().toString().equals(value.path("project").asString())
                    || !value.path("name").isString()) throw failure(ErrorCode.REFUSED);
            return value;
        } catch (JacksonException invalid) {
            throw failure(ErrorCode.REFUSED);
        }
    }

    private JsonNode entries(Repository repository, String folder) throws IOException {
        var listing = repository.list(folder).stream()
                .filter(entry -> !entry.name().isBlank() && !entry.name().startsWith(".")).toList();
        if (listing.size() > MAX_ENTRIES) throw failure(ErrorCode.INVALID_REQUEST);
        return JSON.valueToTree(listing.stream().map(CloudProjectFiles::metadata).toList());
    }

    private JsonNode add(Repository repository, String root, List<String> path, byte[] content) throws IOException {
        String folder = ensureFolders(repository, root, path.subList(0, path.size() - 1));
        String name = path.getLast();
        upload(repository, folder, name, content);
        return JSON.valueToTree(metadata(entry(repository, folder, name)));
    }

    private JsonNode preview(Repository repository, String root, List<String> path) throws IOException {
        var entry = entry(repository, parent(root, path), path.getLast());
        var result = metadata(entry);
        String name = entry.name().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        if (Set.of("readme", "license", "makefile").contains(name)
                || dot >= 0 && TEXT_EXTENSIONS.contains(name.substring(dot + 1))) {
            boolean truncated = entry.size() > MAX_PREVIEW;
            byte[] data = entry.size() == 0 ? new byte[0]
                    : repository.readRange(under(root, path), 0, MAX_PREVIEW);
            String text = text(data, truncated);
            if (text != null) {
                result.put("text", text);
                result.put("truncated", truncated);
            }
        }
        return JSON.valueToTree(result);
    }

    private JsonNode read(Repository repository, String root, List<String> path, long offset, int limit) throws IOException {
        var entry = entry(repository, parent(root, path), path.getLast());
        int length = (int) Math.min(limit, Math.max(0, entry.size() - offset));
        byte[] result = length == 0 ? new byte[0] : repository.readRange(under(root, path), offset, length);
        var response = metadata(entry);
        response.put("content", result);
        response.put("more", offset < entry.size() && entry.size() - offset > result.length);
        return JSON.valueToTree(response);
    }

    private String ensureFolders(Repository repository, String parent, List<String> names) throws IOException {
        String current = parent;
        for (String name : names) {
            String child = current.isEmpty() ? name : current + "/" + name;
            try {
                repository.list(child);
            } catch (FileStorageService.Failure missing) {
                if (missing.code() != FileStorageService.ErrorCode.NOT_FOUND) throw missing;
                try {
                    repository.createFolder(current, name);
                } catch (FileStorageService.Failure race) {
                    if (race.code() != FileStorageService.ErrorCode.CONFLICT) throw race;
                    // A peer may have created this directory after our read.
                    repository.list(child);
                }
            }
            current = child;
        }
        return current;
    }

    private FileStorageService.Entry entry(Repository repository, String folder, String name) throws IOException {
        var found = repository.list(folder).stream().filter(entry -> entry.name().equals(name)).findFirst()
                .orElseThrow(() -> failure(ErrorCode.NOT_FOUND));
        if (found.folder()) throw failure(ErrorCode.REFUSED);
        return found;
    }

    private void upload(Repository repository, String folder, String name, byte[] data) throws IOException {
        try (var input = new ByteArrayInputStream(data)) {
            repository.upload(folder, name, input, data.length);
        }
    }

    private static String parent(String root, List<String> path) {
        return under(root, path.subList(0, path.size() - 1));
    }

    private static String under(String root, List<String> names) {
        return names.isEmpty() ? root : root + "/" + String.join("/", names);
    }

    private static Map<String, Object> metadata(FileStorageService.Entry entry) {
        return new HashMap<>(Map.of("name", entry.name(), "directory", entry.folder(), "size", entry.size(),
                "modified", entry.createdAt() == null ? 0L : entry.createdAt().toEpochMilli()));
    }

    private static String text(byte[] bytes, boolean truncated) {
        var input = ByteBuffer.wrap(bytes);
        var decoded = CharBuffer.allocate(bytes.length);
        var result = StandardCharsets.UTF_8.newDecoder().decode(input, decoded, !truncated);
        if (result.isError()) return null;
        String text = decoded.flip().toString();
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        return text.codePoints().noneMatch(ch -> Character.isISOControl(ch) && ch != '\n' && ch != '\r' && ch != '\t')
                ? text : null;
    }

    private static FileFailure failure(ErrorCode code) {
        return new FileFailure(code, "云端项目文件操作未完成");
    }
}
