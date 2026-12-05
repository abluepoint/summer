package com.abluepoint.summer.sample.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.abluepoint.summer.sample.mail.MailTemplates;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = "summer.sample.security.master-key=security-email-test")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Testcontainers(disabledWithoutDocker = true)
class SecurityEmailVerificationHttpTest extends IdentityHttpSupport {
    private static final String CONTACTS = "/api/v1/profile/security-contacts";
    private static final String EMAIL = CONTACTS + "/email";
    private static final String SEND = EMAIL + "/verification-code";

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry properties) {
        properties.add("spring.data.redis.host", REDIS::getHost);
        properties.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired AuthUserService users;
    @Autowired AuthUserRepository repository;
    @Autowired StringRedisTemplate redis;
    @Autowired ObjectMapper json;
    @MockitoBean MailTemplates mail;

    @Test
    void bindsAndConsumesTheRedisChallengeBeforeUpdatingTheEmail() throws Exception {
        identityFacts();
        String owner = "email-owner-" + UUID.randomUUID();
        String other = "email-other-" + UUID.randomUUID();
        String password = UUID.randomUUID().toString();
        String target = "verified@example.test";
        users.create(owner, password);
        users.create(other, password);
        users.saveManagedContacts(owner, new AuthUserService.SecurityContacts(null, "old@example.test", false));
        String token = "Bearer " + login(owner, password);
        String otherToken = "Bearer " + login(other, password);

        mvc.perform(post(SEND).contentType(MediaType.APPLICATION_JSON).content(body(target, password, null)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(SEND).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(body(target, "wrong-password", null))).andExpect(status().isBadRequest());
        verifyNoInteractions(mail);

        mvc.perform(post(SEND).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(body(target, password, null))).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.expiresInSeconds").value(600))
                .andExpect(jsonPath("$.data.retryAfterSeconds").value(60))
                .andExpect(jsonPath("$.data.verificationCode").doesNotHaveJsonPath());
        var code = ArgumentCaptor.forClass(String.class);
        verify(mail).sendSecurityEmailVerification(eq(target), code.capture(), eq(10L));
        assertThat(code.getValue()).matches("[0-9]{6}");
        String key = "summer:sample:security-email:{" + repository.findByUsername(owner).orElseThrow().getId() + "}";
        assertThat(redis.opsForHash().get(key, "proof")).asString().matches("[a-f0-9]{64}");
        assertThat(redis.getExpire(key)).isBetween(570L, 600L);
        mvc.perform(post(SEND).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(body("different@example.test", password, null))).andExpect(status().isConflict());

        mvc.perform(put(EMAIL).header("Authorization", otherToken).contentType(MediaType.APPLICATION_JSON)
                .content(body(target, password, code.getValue()))).andExpect(status().isBadRequest());
        mvc.perform(put(EMAIL).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(body("different@example.test", password, code.getValue()))).andExpect(status().isBadRequest());
        mvc.perform(get(CONTACTS).header("Authorization", token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.securityEmail").value("old@example.test"))
                .andExpect(jsonPath("$.data.securityEmailVerified").value(false));

        mvc.perform(put(EMAIL).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(body(target, password, code.getValue()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.securityEmail").value(target))
                .andExpect(jsonPath("$.data.securityEmailVerified").value(true));
        assertThat(redis.hasKey(key)).isFalse();
        mvc.perform(put(EMAIL).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(body(target, password, code.getValue()))).andExpect(status().isBadRequest());

        redis.expire(key + ":send", Duration.ZERO);
        mvc.perform(post(SEND).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(body(target, password, null))).andExpect(status().isOk());
        var resentCode = ArgumentCaptor.forClass(String.class);
        verify(mail, times(2)).sendSecurityEmailVerification(eq(target), resentCode.capture(), eq(10L));
        redis.expire(key, Duration.ZERO);
        mvc.perform(put(EMAIL).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(body(target, password, resentCode.getValue()))).andExpect(status().isBadRequest());

        redis.expire(key + ":send", Duration.ZERO);
        mvc.perform(post(SEND).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(body(target, password, null))).andExpect(status().isOk());
        var latestCode = ArgumentCaptor.forClass(String.class);
        verify(mail, times(3)).sendSecurityEmailVerification(eq(target), latestCode.capture(), eq(10L));
        String wrongCode = latestCode.getValue().equals("000000") ? "000001" : "000000";
        for (int attempt = 0; attempt < 5; attempt++)
            mvc.perform(put(EMAIL).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                    .content(body(target, password, wrongCode))).andExpect(status().isBadRequest());
        assertThat(redis.hasKey(key)).isFalse();
        mvc.perform(put(EMAIL).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(body(target, password, latestCode.getValue()))).andExpect(status().isBadRequest());

        mvc.perform(put(EMAIL).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(body(null, password, null))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.securityEmail").isEmpty())
                .andExpect(jsonPath("$.data.securityEmailVerified").value(false));
    }

    private String body(String email, String password, String code) {
        var request = json.createObjectNode().put("securityEmail", email).put("currentPassword", password);
        if (code != null) request.put("verificationCode", code);
        return request.toString();
    }
}
