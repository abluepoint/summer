package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:plugintask;MODE=MySQL;DB_CLOSE_DELAY=0",
        "summer.plugin.enabled=true"})
@AutoConfigureMockMvc
@Import(CurrentManagedAuthorizationTestFixture.class)
@DirtiesContext
class PluginTaskHttpTest {
    private static final String BASE = "/api/v1/platform/plugins";
    private static final String PLUGIN = BASE + "/task-example";
    private static final String TASKS = "/api/v1/platform/tasks";
    private static final String ADMIN = "platform.plugins.write";
    private static final String READ = "platform.tasks.read";
    private static final String WRITE = "platform.tasks.write";
    @TempDir static Path store;
    @DynamicPropertySource static void configure(DynamicPropertyRegistry props) {
        props.add("summer.plugin.store", () -> store.toString());
        props.add("summer.plugin.work-directory", () -> store.resolve("work").toString());
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired CurrentManagedAuthorizationTestFixture grants;

    @Test void taskOnlyBundlePublishesTypedParametersAndRespectsItsInstallationLifetime() throws Exception {
        grants.grantHandlers(Domain.platform(), "spring-admin", (h, path, method) ->
                h.getBeanType() == PluginController.class && path.startsWith(BASE));
        grants.grantHandlers(Domain.platform(), "task-admin", (h, path, method) ->
                h.getBeanType().getSimpleName().equals("TaskSchedulerController"));
        String digest;
        try (var jar = getClass().getResourceAsStream("/fixtures/task-example.jar")) {
            var preview = mvc.perform(multipart(BASE + "/package").file(new MockMultipartFile(
                            "file", "tasks.jar", "application/java-archive", jar.readAllBytes())).with(admin()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.endpoints").isEmpty())
                    .andExpect(jsonPath("$.data.taskTypes[0].parameters[3].defaultValue").value(false))
                    .andExpect(jsonPath("$.data.taskTypes[0].handler").doesNotExist())
                    .andExpect(jsonPath("$.data.taskTypes[1].parameters[0].type").value("DATE"))
                    .andReturn().getResponse().getContentAsString();
            digest = com.jayway.jsonpath.JsonPath.read(preview, "$.data.artifactDigest");
        }
        var registration = """
                {"pluginId":"task-example","version":"1.0.2","artifactDigest":"%s"}
                """.formatted(digest);
        mvc.perform(change(post(BASE).contentType("application/json").content(registration), 0))
                .andExpect(status().isCreated());
        mvc.perform(change(post(PLUGIN + ":enable"), 1)).andExpect(status().isOk());
        String type = db.queryForObject("select install_id from summer_plugin where plugin_id='task-example'",String.class);
        String key = "p:" + type + ":textLength";
        mvc.perform(get(TASKS + "/types").with(operator(READ))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.pluginId == 'task-example')]").isNotEmpty());
        mvc.perform(get(TASKS).param("previewCron","0 0 9 * * ?").with(operator(READ)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.times.length()").value(5));
        var body = """
                {"name":"Check","taskType":"%s","cronExpression":"0 0 0 1 1 ? 2099","parameters":{"text":"ok"}}
                """.formatted(key);
        var saved = mvc.perform(post(TASKS).contentType("application/json").content(body).with(operator(WRITE)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.parameters.limit").value(100))
                .andExpect(jsonPath("$.data.parameters.trim").value(false)).andReturn().getResponse().getContentAsString();
        String id = com.jayway.jsonpath.JsonPath.read(saved,"$.data.taskId");
        mvc.perform(patch(TASKS + "/" + id).header("If-Match","\"0\"").contentType("application/json")
                .content("""
                        {"parameters":{"text":"x","unit":"unknown"}}
                        """).with(operator(WRITE))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(11801));
        mvc.perform(post(TASKS + "/" + id + ":trigger").header("Idempotency-Key","manual-one").with(operator(WRITE)))
                .andExpect(status().isAccepted());
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(8)).until(() ->
                db.queryForObject("select count(*) from summer_task_execution where task_id=? and status='SUCCESS'",
                        Integer.class,id) == 1);
        mvc.perform(change(post(PLUGIN + ":disable"), 2)).andExpect(status().isOk());
        mvc.perform(get(TASKS).with(operator(READ))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].available").value(false))
                .andExpect(jsonPath("$.data.items[0].recentRuns[0].status").value("SUCCESS"));
        mvc.perform(post(TASKS + "/" + id + ":trigger").header("Idempotency-Key","manual-two").with(operator(WRITE)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(11802));
        mvc.perform(change(post(PLUGIN + ":enable"), 3)).andExpect(status().isOk());
        mvc.perform(get(TASKS).with(operator(READ))).andExpect(jsonPath("$.data.items[0].nextRunAt").isNotEmpty());
        mvc.perform(change(post(PLUGIN + ":disable"), 4)).andExpect(status().isOk());
        mvc.perform(change(post(PLUGIN + ":uninstall"), 5)).andExpect(status().isOk());
        mvc.perform(get(TASKS).with(operator(READ))).andExpect(jsonPath("$.data.items[0].available").value(false))
                .andExpect(jsonPath("$.data.items[0].parameters.text").value("ok"));
    }

    private static RequestPostProcessor admin() {
        return jwt().jwt(t -> t.subject("spring-admin").claim("scope",ADMIN)
                        .claim("platform_capabilities",List.of(ADMIN)))
                .authorities(new SimpleGrantedAuthority("SCOPE_" + ADMIN));
    }

    private static MockHttpServletRequestBuilder change(MockHttpServletRequestBuilder request, int revision) {
        return request.header("If-Match","\"" + revision + "\"").header("Idempotency-Key","spring-" + revision).with(admin());
    }

    private static RequestPostProcessor operator(String capability) {
        return jwt().jwt(token -> token.claim("scope", capability).subject("task-admin")
                        .claim("platform_capabilities", List.of(capability)))
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_" + capability));
    }
}
