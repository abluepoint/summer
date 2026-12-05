package com.abluepoint.summer.sample.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.mock.web.MockHttpSession;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class LoginLogsHttpTest extends IdentityHttpSupport {
    private static final String LOGS = "/api/v1/platform/login-logs";
    @Autowired AuthUserService users;

    @Test
    void recordsAccountLoginOutcomesAndRestrictsSearchToGrantedUsers() throws Exception {
        var authorization = identityFacts();
        String username = "log-subject-" + UUID.randomUUID();
        String reader = "log-reader-" + UUID.randomUUID();
        String password = UUID.randomUUID().toString();
        String wrong = UUID.randomUUID().toString();
        String agent = "LoginLogFixture/1.0";
        users.create(username, password);
        users.create(reader, password);
        String ungranted = "Bearer " + login(reader, password);
        mvc.perform(get(LOGS)).andExpect(status().isUnauthorized());
        mvc.perform(get(LOGS).header("Authorization", ungranted)).andExpect(status().isForbidden());

        mvc.perform(post("/login").session(new MockHttpSession()).with(csrf())
                .param("username", username).param("password", wrong).header("User-Agent", agent)
                .with(request -> { request.setRemoteAddr("192.0.2.24"); return request; }))
                .andExpect(redirectedUrl("/login?error"));
        mvc.perform(post("/login").session(new MockHttpSession()).with(csrf())
                .param("username", username).param("password", password).header("User-Agent", agent)
                .with(request -> { request.setRemoteAddr("192.0.2.25"); return request; }))
                .andExpect(status().is3xxRedirection());

        String role = authorization.grantHandlers(Domain.platform(), reader, (handler, path, method) -> path.equals(LOGS));
        String bearer = "Bearer " + login(reader, password, "openid profile platform.capabilities.read");
        var response = mvc.perform(get(LOGS).header("Authorization", bearer).param("keyword", username)
                        .param("size", "1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].loginType").value("ACCOUNT"))
                .andExpect(jsonPath("$.data.items[0].username").value(username))
                .andExpect(jsonPath("$.data.items[0].loginAddress").value("192.0.2.25"))
                .andExpect(jsonPath("$.data.items[0].browser").value(agent))
                .andExpect(jsonPath("$.data.items[0].result").value("SUCCESS"))
                .andExpect(jsonPath("$.data.items[0].loginDate").isNotEmpty())
                .andReturn();
        assertThat(response.getResponse().getContentAsString()).doesNotContain(password, wrong);
        mvc.perform(get(LOGS).header("Authorization", bearer).param("keyword", username)
                        .param("size", "1").param("page", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].result").value("FAILURE"));
        mvc.perform(get(LOGS).header("Authorization", bearer).param("keyword", "192.0.2.24")
                        .param("result", "FAILURE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1));
        mvc.perform(get(LOGS).header("Authorization", bearer).param("result", "UNKNOWN"))
                .andExpect(status().isBadRequest());
        authorization.revoke(Domain.platform(), reader, role);
        mvc.perform(get(LOGS).header("Authorization", bearer)).andExpect(status().isForbidden());
    }
}
