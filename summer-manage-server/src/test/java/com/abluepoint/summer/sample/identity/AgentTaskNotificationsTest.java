package com.abluepoint.summer.sample.identity;

import static org.mockito.Mockito.*;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class AgentTaskNotificationsTest {
    private final AgentTaskNotifications.Target target = new AgentTaskNotifications.Target("tenant", UUID.randomUUID(), null);
    private final SystemMessages messages = mock(SystemMessages.class);
    private final AgentTaskNotifications notifications = new AgentTaskNotifications(messages);

    private AgentTaskNotifications.Delivery bind() {
        var jwt = Jwt.withTokenValue("test").header("alg", "none").subject("reader")
                .claim("summer_identity_source", "local-user").build();
        when(messages.accountId("reader")).thenReturn(42L);
        return notifications.onSuccess(new JwtAuthenticationToken(jwt, List.of()));
    }

    @Test
    void clipsLongResultsWithoutBreakingUnicodeAndKeepsTheOriginalRecipient() {
        var delivery = bind();
        when(messages.accountId("reader")).thenReturn(43L);
        String prefix = "核对".repeat(89) + "完📦";
        delivery.send(target, "库存核对", prefix + "补充说明", 5);
        verify(messages).send(null, 42L, "Agent 任务已完成 · 库存核对", prefix + "…", null, target);
    }

    @Test
    void blankRepliesReportActualDurationAndMissingNamesHaveNoIds() {
        bind().send(target, " ", " \n ", 13);
        verify(messages).send(null, 42L, "Agent 任务已完成 · 未命名会话", "本轮耗时 13 秒，Agent 未返回文字结果。", null, target);
    }

    @Test
    void omitsExplicitCredentialsFromTheTitleAndResult() {
        bind().send(target, "更新配置 密码：example", "已保存配置。\nAPI_KEY=example", 7);
        verify(messages).send(null, 42L, "Agent 任务已完成 · 更新配置（敏感内容已隐藏）",
                "已保存配置。（敏感内容已隐藏）", null, target);
    }
}
