package com.abluepoint.summer.sample.development;

import static com.abluepoint.summer.sample.development.AgentRuntime.*;

import java.util.*;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Render only visible message fields from the current thread. Tool results and internal context stay private. */
final class CodexMessages {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String REPLY = "send_user_message_question_reply";
    private static final Pattern DELEGATION = Pattern.compile(
            "(?s)^<codex_delegation>\\s*(?:<source_thread_id>[^<]*</source_thread_id>\\s*)?<input>(.*)</input>\\s*</codex_delegation>$");
    private static final Set<String> SEND = Set.of("send_message_to_thread", "create_thread");
    // Older app servers do not set a phase on ordinary replies.
    private static final Set<String> PHASES = Set.of("", "commentary", "partial_answer", "final_answer");

    private CodexMessages() {}

    static boolean visible(JsonNode item) {
        if ("agentMessage".equals(item.path("type").asString(""))
                && !PHASES.contains(item.path("phase").asString(""))) return false;
        return "show".equals(item.path("moderation").path("display").path("mode").asString("show"));
    }

    static boolean inline(JsonNode item) {
        return "agentMessage".equals(item.path("type").asString(""))
                && ("async".equals(item.path("delivery").asString(""))
                || "partial_answer".equals(item.path("phase").asString(""))
                || !item.path("questions").isEmpty());
    }

    static boolean finalAnswer(JsonNode item) {
        return "agentMessage".equals(item.path("type").asString("")) && visible(item)
                && !inline(item) && !CodexSteps.commentary(item);
    }

    static String delegation(JsonNode item) {
        if (!"functionCallOutput".equals(item.path("type").asString(""))
                || !"delegation".equals(item.path("kind").asString(""))
                || codexTool(item.path("namespace").asString(""), item.path("name").asString("")).isEmpty()
                || !visible(item)) return "";
        var output = item.path("output");
        if (output.isString()) return unpack(output.asString());
        var parts = new StringJoiner("\n");
        if (output.isArray()) for (var part : output)
            if ("input_text".equals(part.path("type").asString("")) && part.path("text").isString())
                parts.add(part.path("text").asString());
        return unpack(parts.toString());
    }

    private static String codexTool(String namespace, String name) {
        if ("codex_app".equals(namespace) || "mcp__codex_app".equals(namespace))
            return SEND.contains(name) ? name : "";
        if (namespace.isEmpty()) for (var tool : SEND)
            if (name.equals("codex_app." + tool) || name.equals("mcp__codex_app__" + tool)) return tool;
        return "";
    }

    private static String unpack(String raw) {
        String value = raw.strip();
        if (!value.startsWith("<codex_delegation>")) return value;
        var match = DELEGATION.matcher(value);
        return match.matches() ? match.group(1).strip() : "";
    }

    static String preview(String raw) {
        String text = raw.strip();
        if (text.startsWith("<codex_delegation>")) text = unpack(text);
        else if (isReply(text)) text = feedback(text);
        else return raw;
        return text.lines().filter(line -> !line.isBlank()).findFirst().orElse("");
    }

    static StepChanged earlierAnswer(String id, String text) {
        if (id == null || id.isBlank() || text == null || text.isBlank()) return null;
        return new StepChanged(id, "notice", CodexSteps.clipped(text.strip(), 16384), StepState.SUCCEEDED);
    }

    static String userText(JsonNode item) {
        if (!visible(item)) return "";
        var text = new StringJoiner("\n");
        for (var part : item.path("content"))
            if ("text".equals(part.path("type").asString("")) && part.path("text").isString())
                text.add(CodexDesktopPrompt.parse(part.path("text").asString()).text());
        return text.toString().strip();
    }

    static boolean isReply(String text) { return text.startsWith("<" + REPLY + ">"); }

    private static String feedback(String text) {
        if (!isReply(text)) return text;
        if (!text.endsWith("</" + REPLY + ">") || text.length() > 262144) return "";
        try {
            var replies = JSON.readTree(text.substring(REPLY.length() + 2, text.length() - REPLY.length() - 3));
            if (!replies.isArray()) return "";
            var lines = new StringJoiner("\n");
            for (var reply : replies) {
                if (!reply.path("answer").isString()) continue;
                String answer = reply.path("answer").asString().strip();
                if (!answer.isEmpty()) lines.add(answer);
            }
            return lines.toString();
        } catch (JacksonException invalid) { return ""; }
    }

    static StepChanged step(JsonNode item, boolean started) {
        if (started || !visible(item)) return null;
        String id = item.path("id").asString("");
        if (id.isBlank()) return null;
        String type = item.path("type").asString("");
        String label, kind;
        if (inline(item)) {
            var parts = new LinkedHashSet<String>();
            var body = item.path("text").asString("").strip();
            if (!body.isEmpty()) parts.add(body);
            for (var question : item.path("questions")) {
                String title = question.path("title").asString("").strip();
                if (!title.isEmpty() && !body.contains(title)) parts.add(title);
            }
            label = String.join("\n", parts);
            kind = item.path("questions").isEmpty() ? "notice" : "question";
        } else if (type.equals("userMessage")) {
            kind = "feedback";
            label = feedback(userText(item));
        } else if (type.equals("functionCallOutput")) {
            kind = "dot";
            label = delegation(item);
        } else if ((type.equals("mcpToolCall") || type.equals("dynamicToolCall"))
                && "completed".equals(item.path("status").asString(""))
                && item.path("success").asBoolean(true) && !item.hasNonNull("error")
                && !item.path("result").path("isError").asBoolean(false)) {
            var tool = codexTool(item.path(type.equals("mcpToolCall") ? "server" : "namespace").asString(""),
                    item.path("tool").asString(""));
            if (tool.isEmpty()) return null;
            var args = item.path("arguments");
            var message = args.has("prompt") ? args.path("prompt") : args.path("message");
            label = message.isString() ? message.asString().strip() : "";
            kind = tool.equals("create_thread") ? "dotTask" : "dotReply";
        } else return null;
        return label.isBlank() ? null : new StepChanged(id, kind, CodexSteps.clipped(label, 16384), StepState.SUCCEEDED);
    }

    static boolean conversation(StepChanged step) {
        return switch (step.kind()) {
            case "question","feedback","notice","dot","dotTask","dotReply" -> true;
            default -> false;
        };
    }
}
