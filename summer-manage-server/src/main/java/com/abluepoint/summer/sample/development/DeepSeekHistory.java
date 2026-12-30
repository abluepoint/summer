package com.abluepoint.summer.sample.development;

import static com.abluepoint.summer.sample.development.AgentExecutionSessions.*;
import static com.abluepoint.summer.sample.development.AgentRuntime.Provider.DEEPSEEK_HARNESS;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

/** Only the bound desktop owner can populate or resolve this index. Never use
 * the browser UUID as an ACP session ID (some Harness IDs start with session-). */
final class DeepSeekHistory {
    record Source(String nativeId, Summary summary) {}
    private volatile Map<UUID, Source> sources = Map.of();

    static UUID id(UUID runtimeId, String nativeId) {
        return UUID.nameUUIDFromBytes(("deepseek:" + runtimeId + ":" + nativeId).getBytes(StandardCharsets.UTF_8));
    }

    Source find(UUID id) { return sources.get(id); }

    void refresh(List<ExecutionRuntimeDirectory.Option> options, List<ExecutionProjects.Project> projects,
                 ExecutionRuntimeDirectory directory, AgentRuntime fallback, Map<String, Summary> rows) {
        var next = new HashMap<UUID, Source>();
        for (var option : options) {
            if (option.provider() != DEEPSEEK_HARNESS) continue;
            try {
                var client = client(directory, fallback, option.id());
                var sessions = client.history(null).path("sessions");
                if (!sessions.isArray()) continue;
                for (var row : sessions) {
                    String nativeId = row.path("sessionId").asString("");
                    String cwd = row.path("cwd").asString("");
                    if (!nativeId.matches("[A-Za-z0-9_-]{1,128}") || !RemoteCodexChannel.validProjectDirectory(cwd)
                            || row.path("updatedAt").asLong(0) <= 0) continue;
                    var project = row.path("grouped").asBoolean(false) ? projects.stream()
                            .filter(p -> option.id().equals(p.runtimeId()) && cwd.equals(p.localDirectory()))
                            .map(ExecutionProjects.Project::id).findFirst().orElse(null) : null;
                    var key = id(option.id(), nativeId);
                    var summary = summary(row, key, option.id(), project);
                    next.put(key, new Source(nativeId, summary));
                    rows.put(key.toString(), summary);
                }
            } catch (IOException | IllegalArgumentException unavailable) {
                // A disconnected or pre-history bridge must not hide other runtimes.
            }
        }
        sources = Map.copyOf(next);
    }

    private static ClientAgentRuntime client(ExecutionRuntimeDirectory directory, AgentRuntime fallback, UUID runtime)
            throws IOException {
        if (directory.executor(runtime, DEEPSEEK_HARNESS, fallback) instanceof ClientAgentRuntime client) return client;
        throw new IOException("History unavailable");
    }

    private static Summary summary(JsonNode row, UUID id, UUID runtime, UUID project) {
        boolean busy = row.path("writerBusy").asBoolean(false);
        return new Summary(id, row.path("title").asString("DeepSeek"), Instant.ofEpochMilli(row.path("updatedAt").asLong()),
                row.path("cwd").asString(), runtime, project, false, busy && row.path("openTurn").asBoolean(false),
                false, busy);
    }

    Detail read(Source source, ExecutionRuntimeDirectory directory, AgentRuntime fallback) {
        var saved = source.summary();
        try {
            var row = client(directory, fallback, saved.runtimeId()).history(source.nativeId());
            if (!source.nativeId().equals(row.path("sessionId").asString(""))
                    || !saved.workspace().equals(row.path("cwd").asString("")) || !row.path("turns").isArray())
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            var session = summary(row, saved.id(), saved.runtimeId(), saved.projectId());
            var turns = new ArrayList<Turn>();
            for (var item : row.path("turns")) {
                long number = item.path("number").asLong(-1);
                if (number < 0) continue;
                var status = switch (item.path("status").asString("")) {
                    case "SUCCEEDED" -> "SUCCEEDED";
                    case "INTERRUPTED" -> "INTERRUPTED";
                    case "FAILED" -> "FAILED";
                    default -> Boolean.TRUE.equals(session.desktopRunning()) ? "DESKTOP_RUNNING" : "UNKNOWN";
                };
                long seconds = Math.max(0, item.path("ended").asLong(0) - item.path("started").asLong(0)) / 1000;
                turns.add(new Turn(id(saved.id(), Long.toString(number)), item.path("prompt").asString(""),
                        item.path("model").asString(null), null, item.path("text").asString(""), "", status,
                        "FAILED".equals(status) ? "DeepSeek Harness 执行失败" : "", seconds, List.of(), List.of(), List.of()));
            }
            return new Detail(session, List.copyOf(turns), AgentRuntime.PermissionPolicy.ASK,
                    ClientAgentRuntime.contextUsage(row.path("contextUsage")));
        } catch (IOException | IllegalArgumentException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "无法读取 DeepSeek 会话，请刷新会话列表");
        }
    }
}
