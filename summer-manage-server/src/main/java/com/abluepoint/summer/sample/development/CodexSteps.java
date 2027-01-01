package com.abluepoint.summer.sample.development;

import static com.abluepoint.summer.sample.development.AgentRuntime.*;

import tools.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.regex.Pattern;

/** Compact, user-facing items shared by live execution and desktop history. */
final class CodexSteps {
    static final int LIMIT = 128;

    static boolean commentary(JsonNode item) {
        return "agentMessage".equals(item.path("type").asString(""))
                && "commentary".equals(item.path("phase").asString(""));
    }

    static StepChanged from(JsonNode item, boolean started) {
        return from(item, started, true);
    }

    static StepChanged from(JsonNode item, boolean started, boolean includeOutput) {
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
        var shell = "commandExecution".equals(type) ? shell(item, includeOutput) : null;
        Integer files = "fileChange".equals(type) && !item.path("changes").isEmpty() ? item.path("changes").size() : null;
        return new StepChanged(id, kind, label, state, shell, files);
    }

    private static final Pattern TERMINAL = Pattern.compile("\\x1b\\[[0-9;?]*[ -/]*[@-~]|[\\p{Cc}&&[^\\n\\t\\r]]");
    private static final Pattern PRIVATE_KEY = Pattern.compile(
            "(?s)-----BEGIN [A-Z ]*PRIVATE KEY-----.*?(?:-----END [A-Z ]*PRIVATE KEY-----|\\z)");
    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?i)(?:authorization|cookie|password|passwd|secret|token|api[_-]?key|access[_-]?key)[\"']?\\h*[:=]\\h*"
            + "|\\b(?:basic|bearer)\\h+|--(?:password|token|api-key|secret|user)\\h+"
            + "|://[^\\s/:@]+:[^\\s/@]+@|\\b(?:sk-|gh[pousr]_)[a-z0-9_-]{16,}");

    static String commandText(String text, int limit) {
        String value = TERMINAL.matcher(clipped(text, limit)).replaceAll("");
        value = PRIVATE_KEY.matcher(value).replaceAll("[已隐藏私钥]");
        // Drop the remainder of a sensitive line, including quoted values with spaces.
        return value.lines().map(line -> {
            var match = CREDENTIAL.matcher(line);
            return match.find() ? line.substring(0, match.start()) + "[已隐藏敏感信息]" : line;
        }).collect(java.util.stream.Collectors.joining("\n"));
    }

    private static ShellCommand shell(JsonNode item, boolean includeOutput) {
        String command = item.path("command").asString("");
        if (command.isBlank()) return null;
        if (!includeOutput) return new ShellCommand(commandText(command, 240), null, null);
        String output = item.path("aggregatedOutput").asString(null);
        return new ShellCommand(commandText(command, 16384), output == null ? null : commandText(output, 65536),
                item.path("exitCode").isNumber() ? item.path("exitCode").asInt() : null);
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
        var previous = entries.get(step.stepId());
        if (step.shell() == null && previous != null && previous.shell() != null && previous.kind().equals(step.kind())) {
            step = new StepChanged(step.stepId(), step.kind(), step.label(), step.state(), previous.shell(), step.fileCount());
        }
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
