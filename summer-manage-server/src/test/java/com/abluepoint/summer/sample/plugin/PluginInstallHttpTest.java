package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.plugin.api.PluginRelease;
import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import com.abluepoint.summer.verification.PluginBootCheck;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:pluginInstall;MODE=MySQL;DB_CLOSE_DELAY=0",
        "summer.plugin.enabled=true"})
@AutoConfigureMockMvc
@Import(CurrentManagedAuthorizationTestFixture.class)
@DirtiesContext
class PluginInstallHttpTest {
    private static final String BASE = "/api/v1/platform/plugins";
    private static final String PLUGIN = BASE + "/echo-demo";
    private static final String WRITE = "platform.plugins.write";
    @TempDir static Path directory;
    @Autowired MockMvc mvc;
    @Autowired CurrentManagedAuthorizationTestFixture grants;
    @Autowired PluginRuntime runtime;
    @Autowired PluginReleases releases;
    @Autowired OsgiPluginOperations operations;
    @Autowired RequestMappingHandlerMapping requestMappingHandlerMapping;

    @DynamicPropertySource static void configure(DynamicPropertyRegistry properties) {
        properties.add("summer.plugin.work-directory", () -> directory.resolve("work").toString());
    }

    @Test void aPrivatePreviewInstallsOnlyItsOwnBytesWithoutAPreconfiguredStore() throws Exception {
        for (var actor : List.of("uploader", "other-manager"))
            grants.grantHandlers(Domain.platform(), actor, (h, path, method) ->
                    h.getBeanType() == PluginController.class && path.startsWith(BASE));
        var first = PluginBootCheck.fixture(directory, "1.0.0");
        var other = PluginBootCheck.fixture(directory, "2.0.0");
        var upload = directory.resolve("work/uploads/" + first.main().sha256() + ".jar");
        mvc.perform(install(first, "uploader", "before")).andExpect(status().isConflict());
        mvc.perform(preview(first)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.artifactDigest").value(first.artifactDigest()))
                .andExpect(jsonPath("$.data.approved").doesNotExist());
        mvc.perform(install(first, "other-manager", "stolen")).andExpect(status().isConflict());
        mvc.perform(install(other, "uploader", "swapped")).andExpect(status().isConflict());
        assertThat(upload).doesNotExist();
        assertThat(runtime.installedBundles()).isEmpty();
        Path temporary;
        try (var paths = Files.walk(directory.resolve("work"))) {
            var previews = paths.filter(f -> f.getFileName().toString().startsWith("upload-")).toList();
            assertThat(previews).hasSize(1);
            temporary = previews.getFirst();
        }
        Files.writeString(temporary, "changed since preview");
        mvc.perform(install(first, "uploader", "altered")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(32102));
        assertThat(temporary).doesNotExist();
        assertThat(upload).doesNotExist();
        assertThat(releases.findById(first.artifactDigest())).isEmpty();
        mvc.perform(preview(first)).andExpect(status().isOk());
        mvc.perform(install(first, "uploader", "register")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.compatible").value(true));
        mvc.perform(install(first, "uploader", "register")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.revision").value(1));
        assertThat(upload).hasSameBinaryContentAs(directory.resolve(first.main().sha256() + ".jar"));
        assertThat(runtime.installedBundles()).isEmpty();
        mvc.perform(post(PLUGIN + ":enable").with(admin("uploader"))
                .header("Idempotency-Key", "start").header("If-Match", "\"1\"")).andExpect(status().isOk());
        var revision = new PluginRuntime.Revision("echo-demo", first.artifactDigest(), 2);
        mvc.perform(preview(other)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.installedVersion").value(first.version()));
        mvc.perform(install(other, "uploader", "overwrite")).andExpect(status().isConflict());
        assertThat(requestMappingHandlerMapping.getHandlerMethods().keySet()).flatExtracting(m -> m.getPatternValues())
                .noneMatch(path -> path.startsWith(BASE) && (path.endsWith(":preflight") || path.endsWith(":upgrade")));
        for (var action : List.of(":preflight", ":upgrade"))
            mvc.perform(post(PLUGIN + action).with(admin("uploader")).header("If-Match", "\"2\"")
                    .header("Idempotency-Key", action.substring(1)).contentType("application/json").content("{}"))
                    .andExpect(status().is4xxClientError());
        assertThat(releases.findById(other.artifactDigest())).isEmpty();
        assertThat(runtime.ready(revision)).isTrue();

        runtime.release(first);
        Files.writeString(upload, "changed");
        operations.restore();
        assertThat(runtime.ready(revision)).isFalse();
        Files.copy(directory.resolve(first.main().sha256() + ".jar"), upload, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        operations.restore();
        assertThat(runtime.ready(revision)).isTrue();
    }

    private RequestBuilder preview(PluginRelease release) throws Exception {
        return multipart(BASE + "/package").file(new MockMultipartFile("file", "demo.jar", "application/java-archive",
                Files.readAllBytes(directory.resolve(release.main().sha256() + ".jar")))).with(admin("uploader"));
    }

    private MockHttpServletRequestBuilder install(PluginRelease release, String actor, String key) {
        return post(BASE).with(admin(actor)).header("If-Match", "\"0\"").header("Idempotency-Key", key)
                .contentType("application/json").content("""
                        {"pluginId":"echo-demo","version":"%s","artifactDigest":"%s"}
                        """.formatted(release.version(), release.artifactDigest()));
    }

    private RequestPostProcessor admin(String actor) {
        return jwt().jwt(t -> t.subject(actor).claim("scope", WRITE).claim("platform_capabilities", List.of(WRITE)))
                .authorities(new SimpleGrantedAuthority("SCOPE_" + WRITE));
    }
}
