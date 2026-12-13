package com.abluepoint.summer.sample.identity;

import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

@Service
public class AgentTaskNotifications {
    private final SystemMessages messages;

    AgentTaskNotifications(SystemMessages messages) {
        this.messages = messages;
    }

    // Bind the account at submission. Never retain a session or resolve a recycled username on completion.
    public Runnable onSuccess(Authentication actor, UUID chatId, UUID runId) {
        final long account;
        try {
            account = messages.accountId(LocalConsoleIdentityClaims.localSubject(actor));
        } catch (AccessDeniedException noPersonalInbox) {
            return () -> {};
        }
        return () -> messages.send(null, account, "Agent 任务已完成",
                "会话 " + chatId.toString().substring(0, 8) + " 的任务已完成。请前往「Agent 执行」查看结果。任务 ID：" + runId, null);
    }
}
