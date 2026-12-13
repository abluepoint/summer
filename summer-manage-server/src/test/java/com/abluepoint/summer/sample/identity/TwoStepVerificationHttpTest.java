package com.abluepoint.summer.sample.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.abluepoint.summer.sample.mail.MailTemplates;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.apache.commons.codec.binary.Base32;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = "summer.sample.security.master-key=two-step-test")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Testcontainers(disabledWithoutDocker = true)
class TwoStepVerificationHttpTest extends IdentityHttpSupport {
    private static final String PROFILE = "/api/v1/profile";
    private static final String SETTINGS = PROFILE + "/two-step-verification";
    private static final String CHECK = "/login/two-step";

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
    @Autowired LoginLogs loginLogs;
    @Autowired ObjectMapper json;
    @MockitoBean MailTemplates mail;

    @Test
    void authenticatorEnrollmentRequiresProofAndEnforcesSingleUseAtLogin() throws Exception {
        String username = "authenticator-" + UUID.randomUUID();
        String password = UUID.randomUUID().toString();
        String bearer = newUser(username, password);
        var setup = mvc.perform(post(SETTINGS + "/authenticator/setup").header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON).content(body(Map.of("currentPassword", password))))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.qrCode").isNotEmpty()).andReturn();
        String secret = json.readTree(setup.getResponse().getContentAsString()).path("data").path("secret").asString();
        byte[] seed = new Base32().decode(secret);
        long counter = Instant.now().getEpochSecond() / 30;
        String setupCode = TotpAuthenticator.codeAt(seed, counter);
        putFactor("authenticator", bearer, password, true, setupCode).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authenticatorEnabled").value(true));
        assertThat(repository.findByUsername(username).orElseThrow().twoStepTotpCipher()).doesNotContain(secret);
        mvc.perform(get(PROFILE).header("Authorization", bearer)).andExpect(status().isUnauthorized());
        complete(new MockHttpSession(), "AUTHENTICATOR", setupCode)
                .andExpect(redirectedUrl("/login?twoStep=invalid&method=AUTHENTICATOR"));

        var pending = begin(username, password, "AUTHENTICATOR", true);
        mvc.perform(get(CHECK).session(pending)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emailSent").value(false))
                .andExpect(jsonPath("$.data.emailSendFailed").value(false));
        complete(pending, "AUTHENTICATOR", setupCode)
                .andExpect(redirectedUrl("/login?twoStep=invalid&method=AUTHENTICATOR"));
        assertThat(pending.getMaxInactiveInterval()).isEqualTo(1800);
        var freshCode = TotpAuthenticator.codeAt(seed, counter + 1);
        complete(pending, "AUTHENTICATOR", freshCode).andExpect(status().is3xxRedirection());
        assertThat(pending.getMaxInactiveInterval()).isEqualTo(604800);
        mvc.perform(get(PROFILE).session(pending)).andExpect(status().isOk());
        complete(begin(username, password, "AUTHENTICATOR"), "AUTHENTICATOR", freshCode)
                .andExpect(redirectedUrl("/login?twoStep=invalid&method=AUTHENTICATOR"));
    }

    @Test
    void emailFactorRequiresVerifiedAddressAndBindsItsCodeToThePasswordSession() throws Exception {
        String username = "email-factor-" + UUID.randomUUID();
        String password = UUID.randomUUID().toString();
        String address = "two-step@example.test";
        String bearer = newUser(username, password);
        var currentPassword = Map.of("currentPassword", password);
        mvc.perform(post(SETTINGS + "/email/code").header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON).content(body(currentPassword))).andExpect(status().isConflict());
        var contacts = PROFILE + "/security-contacts/email";
        mvc.perform(post(contacts + "/verification-code").header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("currentPassword", password, "securityEmail", address)))).andExpect(status().isOk());
        var addressCode = ArgumentCaptor.forClass(String.class);
        verify(mail).sendSecurityEmailVerification(eq(address), addressCode.capture(), eq(10L));
        mvc.perform(put(contacts).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("currentPassword", password, "securityEmail", address,
                        "verificationCode", addressCode.getValue())))).andExpect(status().isOk());

        mvc.perform(post(SETTINGS + "/email/code").header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON).content(body(currentPassword))).andExpect(status().isOk());
        var settingsCode = ArgumentCaptor.forClass(String.class);
        verify(mail).sendTwoStepVerification(eq(address), settingsCode.capture(), eq(10L));
        putFactor("email", bearer, password, true, settingsCode.getValue()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emailEnabled").value(true));

        long successfulLogins = loginLogs.search(username, LoginLog.Result.SUCCESS, 0, 20).total();
        var pending = begin(username, password, "EMAIL");
        assertThat(loginLogs.search(username, LoginLog.Result.SUCCESS, 0, 20).total()).isEqualTo(successfulLogins);
        mvc.perform(post(CHECK + "/email").session(pending)).andExpect(status().isForbidden());
        var automaticCode = ArgumentCaptor.forClass(String.class);
        verify(mail, org.mockito.Mockito.times(2)).sendTwoStepVerification(eq(address), automaticCode.capture(), eq(10L));
        for (int refresh = 0; refresh < 2; refresh++) {
            mvc.perform(get(CHECK).session(pending)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.emailSent").value(true))
                    .andExpect(jsonPath("$.data.emailSendFailed").value(false))
                    .andExpect(jsonPath("$.data.retryAfterSeconds").value(org.hamcrest.Matchers.greaterThan(0)));
        }
        verify(mail, org.mockito.Mockito.times(2)).sendTwoStepVerification(eq(address),
                org.mockito.ArgumentMatchers.anyString(), eq(10L));
        String wrongCode = settingsCode.getValue().equals(automaticCode.getValue())
                ? (automaticCode.getValue().equals("000000") ? "000001" : "000000") : settingsCode.getValue();
        complete(pending, "EMAIL", wrongCode)
                .andExpect(redirectedUrl("/login?twoStep=invalid&method=EMAIL"));
        assertThat(loginLogs.search(username, LoginLog.Result.FAILURE, 0, 20).total()).isEqualTo(1);
        mvc.perform(post(CHECK + "/email").session(pending).with(csrf())).andExpect(status().isConflict());

        long accountId = repository.findByUsername(username).orElseThrow().getId();
        redis.delete("summer:sample:security-email:{" + accountId + "}:TWO_STEP_LOGIN:send");
        mvc.perform(post(CHECK + "/email").session(pending).with(csrf())).andExpect(status().isOk());
        var emailCode = ArgumentCaptor.forClass(String.class);
        verify(mail, org.mockito.Mockito.times(3)).sendTwoStepVerification(eq(address), emailCode.capture(), eq(10L));
        var another = begin(username, password, "EMAIL");
        mvc.perform(get(CHECK).session(another)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emailSent").value(false))
                .andExpect(jsonPath("$.data.emailSendFailed").value(true));
        complete(another, "EMAIL", emailCode.getValue())
                .andExpect(redirectedUrl("/login?twoStep=invalid&method=EMAIL"));
        complete(pending, "EMAIL", emailCode.getValue()).andExpect(status().is3xxRedirection());
        assertThat(loginLogs.search(username, LoginLog.Result.SUCCESS, 0, 20).total()).isEqualTo(successfulLogins + 1);
        mvc.perform(get(PROFILE).session(pending)).andExpect(status().isOk());
        mvc.perform(post(CHECK + "/cancel").session(another).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get(CHECK).session(another)).andExpect(status().isBadRequest());

        mvc.perform(put(contacts).session(pending).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.createObjectNode().put("currentPassword", password).putNull("securityEmail").toString()))
                .andExpect(status().isConflict());
        redis.delete("summer:sample:security-email:{" + accountId + "}:TWO_STEP_SETTINGS:send");
        mvc.perform(post(SETTINGS + "/email/code").session(pending).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body(currentPassword))).andExpect(status().isOk());
        var disableCode = ArgumentCaptor.forClass(String.class);
        verify(mail, org.mockito.Mockito.times(4)).sendTwoStepVerification(eq(address), disableCode.capture(), eq(10L));
        mvc.perform(put(SETTINGS + "/email").session(pending).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("currentPassword", password, "enabled", false, "verificationCode", disableCode.getValue()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.emailEnabled").value(false));
        assertThat(login(username, password)).isNotBlank();
    }

    @Test
    void matchesTheRfc6238Sha1TestVectorWithSixDigits() {
        byte[] seed = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        assertThat(TotpAuthenticator.codeAt(seed, 59 / 30)).isEqualTo("287082");
        assertThat(TotpAuthenticator.codeAt(seed, 1111111109 / 30)).isEqualTo("081804");
    }

    private String newUser(String username, String password) throws Exception {
        identityFacts();
        users.create(username, password);
        return "Bearer " + login(username, password);
    }

    private ResultActions putFactor(String factor, String bearer, String password, boolean enabled, String code)
            throws Exception {
        return mvc.perform(put(SETTINGS + "/" + factor).header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("currentPassword", password, "enabled", enabled, "verificationCode", code))));
    }

    private MockHttpSession begin(String username, String password, String method) throws Exception {
        return begin(username, password, method, false);
    }

    private MockHttpSession begin(String username, String password, String method, boolean rememberMe) throws Exception {
        var session = new MockHttpSession();
        session.setMaxInactiveInterval(1800);
        mvc.perform(post("/login").session(session).with(csrf()).param("username", username).param("password", password)
                        .param("rememberMe", Boolean.toString(rememberMe)))
                .andExpect(redirectedUrl("/login?twoStep=required"));
        assertThat(session.getMaxInactiveInterval()).isEqualTo(1800);
        mvc.perform(get(PROFILE).session(session)).andExpect(status().isUnauthorized());
        mvc.perform(get(CHECK).session(session)).andExpect(status().isOk()).andExpect(jsonPath("$.data.factors[0]").value(method));
        return session;
    }

    private ResultActions complete(MockHttpSession session, String method, String code) throws Exception {
        return mvc.perform(post("/login").session(session).with(csrf())
                .param("twoStepMethod", method).param("verificationCode", code));
    }

    private String body(Map<String, ?> values) {
        return json.writeValueAsString(values);
    }
}
