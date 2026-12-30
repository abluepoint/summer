package com.abluepoint.summer.sample.development;

import static com.abluepoint.summer.sample.development.AgentRuntime.*;

import tools.jackson.databind.JsonNode;
import java.util.LinkedHashMap;

/** Compact, user-facing items shared by live execution and desktop history. */
final class CodexSteps {
    static final int LIMIT = 128;

    static boolean commentary(JsonNode item) {
        return "agentMessage".equals(item.path("type").asString(""))
                && "commentary".equals(item.path("phase").asString(""));
    }

    static StepChanged from(JsonNode item, boolean started) {
        String id = item.path("id").asString("");
        if (id.isBlank() || !CodexMessages.visible(item)) return null;
        var message = CodexMessages.step(item, started);
        if (message != null) return message;
        if (commentary(item)) {
            String text = item.path("text").asString("").strip();
            if (started || text.isEmpty()) return null;
            return new StepChanged(id, "commentary", clipped(text, 4096), StepState.SUCCEEDED);
        }
        String type = item.path("type").asString("");
        String kind = switch (type) {
            case "commandExecution" -> commandKind(item);
            case "fileChange" -> "edit";
            case "imageGeneration" -> "image";
            case "mcpToolCall", "dynamicToolCall" -> "tool";
            case "webSearch" -> "webSearch";
            default -> null;
        };
        if (kind == null) return null;
        String label = switch (kind) {
            case "read" -> "读取文件";
            case "search" -> "搜索文件";
            case "list" -> "列出文件";
            case "edit" -> "编辑文件";
            case "image" -> "生成图片";
            case "tool" -> "调用工具";
            case "webSearch" -> "搜索网页";
            default -> "运行命令";
        };
        String status = item.path("status").asString("");
        StepState state = started || status.equals("inProgress") ? StepState.RUNNING : switch (status) {
            case "declined" -> StepState.DENIED;
            case "completed", "" -> item.path("exitCode").asInt(0) == 0 && item.path("success").asBoolean(true)
                    ? StepState.SUCCEEDED : StepState.FAILED;
            default -> StepState.FAILED;
        };
        return new StepChanged(id, kind, label, state);
    }

    private static String commandKind(JsonNode item) {
        String kind = null;
        for (var action : item.path("commandActions")) {
            String next = switch (action.path("type").asString("")) {
                case "read" -> "read";
                case "listFiles" -> "list";
                case "search" -> "search";
                default -> "command";
            };
            if (kind != null && !kind.equals(next)) return "command";
            kind = next;
        }
        return kind == null ? "command" : kind;
    }

    static void remember(LinkedHashMap<String, StepChanged> entries, StepChanged step) {
        // Keep the first position of a started item when its completion arrives after feedback.
        entries.put(step.stepId(), step);
        if (entries.size() <= LIMIT) return;
        // Retain recent activity even in a long conversation. Prefer evicting older tool
        // operations over progress notes and questions with their associated replies.
        String firstNarration = null;
        var it = entries.values().iterator();
        for (int i = 0; i < LIMIT * 3 / 4; i++) {
            var candidate = it.next();
            if (CodexMessages.conversation(candidate)) continue;
            if (firstNarration == null) firstNarration = candidate.stepId();
            if (!"commentary".equals(candidate.kind()) && !"image".equals(candidate.kind())) {
                it.remove();
                return;
            }
        }
        if (firstNarration != null) entries.remove(firstNarration);
        else entries.pollFirstEntry();
    }

    static String clipped(String text, int limit) {
        if (text.length() <= limit) return text;
        return text.substring(0, Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit) + "…";
    }
}
