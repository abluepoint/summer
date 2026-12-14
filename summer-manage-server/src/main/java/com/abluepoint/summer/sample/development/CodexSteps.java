package com.abluepoint.summer.sample.development;

import static com.abluepoint.summer.sample.development.AgentRuntime.*;

import tools.jackson.databind.JsonNode;

/** Compact, user-facing items shared by live execution and desktop history. */
final class CodexSteps {
    static final int LIMIT = 128;

    static boolean commentary(JsonNode item) {
        return "agentMessage".equals(item.path("type").asString(""))
                && "commentary".equals(item.path("phase").asString(""));
    }

    static StepChanged from(JsonNode item, boolean started) {
        String id = item.path("id").asString("");
        if (id.isBlank()) return null;
        if (commentary(item)) {
            String text = item.path("text").asString("").strip();
            String display = item.path("moderation").path("display").path("mode").asString("show");
            if (started || text.isEmpty() || !display.equals("show")) return null;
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

    private static String clipped(String text, int limit) {
        return text.length() <= limit ? text : text.substring(0, limit) + "…";
    }
}
