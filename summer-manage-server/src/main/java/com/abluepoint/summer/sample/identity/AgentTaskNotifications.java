package com.abluepoint.summer.sample.identity;

import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

@Service
public class AgentTaskNotifications {
    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?i)(?:password|passwd|secret|token|api[_-]?key|密码|口令|密钥|令牌|验证码)[\"']?\\s*[:=：]|\\bBearer\\s+");

    public record Target(String tenantId, UUID sessionId, UUID threadId) {
        @com.fasterxml.jackson.annotation.JsonProperty("enterpriseId")
        public String legacyTenantId() { return tenantId; }
    }

    @FunctionalInterface
    public interface Delivery {
        void send(Target target, String sessionTitle, String reply, long seconds);
    }

    private final SystemMessages messages;

    AgentTaskNotifications(SystemMessages messages) {
        this.messages = messages;
    }

    // Bind the account at submission. Never retain a session or resolve a recycled username on completion.
    public Delivery onSuccess(Authentication actor) {
        final long account;
        try {
            account = messages.accountId(LocalConsoleIdentityClaims.localSubject(actor));
        } catch (AccessDeniedException noPersonalInbox) {
            return (target, title, reply, seconds) -> {};
        }
        return (target, title, reply, seconds) -> {
            String name = excerpt(title, 100);
            String result = excerpt(reply, 180);
            messages.send(null, account, "Agent 任务已完成 · " + (name.isEmpty() ? "未命名会话" : name),
                    result.isEmpty() ? "本轮耗时 " + seconds + " 秒，Agent 未返回文字结果。" : result, null, target);
        };
    }

    // Keep Markdown link labels and stop before explicit credentials in the persistent preview.
    private static String excerpt(String text, int limit) {
        String value = text.replaceAll("!?\\[([^\\[\\]\\r\\n]+)]\\([^()\\r\\n]*\\)", "$1")
                .replaceAll("(?m)^#{1,6}\\h+", "")
                .replace("**", "").replace("`", "")
                .replaceAll("(?U)\\s+", " ").strip();
        var credential = CREDENTIAL.matcher(value);
        if (credential.find()) value = value.substring(0, credential.start()).stripTrailing() + "（敏感内容已隐藏）";
        return value.codePointCount(0, value.length()) <= limit ? value
                : value.substring(0, value.offsetByCodePoints(0, limit)).stripTrailing() + "…";
    }
}
