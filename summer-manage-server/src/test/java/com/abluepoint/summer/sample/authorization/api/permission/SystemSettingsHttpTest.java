package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.sample.persistence.JpaQueries;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.abluepoint.summer.sample.authorization.application.permission.MenuPublicationState;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionResourceAssociations;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.PlatformDirectoryInstallation;
import com.abluepoint.summer.sample.storage.FileStoreManager;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = "summer.sample.authorization.managed-bootstrap-domains=PLATFORM:platform")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(RolePermissionHttpTest.Schema.class)
class SystemSettingsHttpTest {
    @TempDir static Path root;
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired JpaQueries queries;
    @Autowired ManagedInterfaceResources resources;
    @Autowired PermissionResourceAssociations associations;
    @Autowired MenuPublicationState publication;
    @Autowired PlatformTransactionManager transactions;
    @Autowired FileStoreManager files;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry properties) {
        properties.add("summer.storage.root", () -> root.toString());
    }

    @Test
    void managesBrandingAndPublishesOnlyDisplayFields() throws Exception {
        db.execute("create table if not exists summer_platform_directory_install (id int primary key)");
        db.execute("create table if not exists summer_file_repository_install (id int primary key)");
        new ResourceDatabasePopulator(new ClassPathResource("db/fixtures/mysql/V238__system_settings.sql"))
                .execute(db.getDataSource());
        db.update("update summer_menu_publication set published=true where publication_id='global'");
        var installer = new PlatformDirectoryInstallation(queries, resources, associations, publication);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(t -> installer.installFiles());
        tx.executeWithoutResult(t -> installer.installFileStoragePolicy());
        String repository = files.register("附件", FileStoreManager.Type.LOCAL, "attachments").id();
        files.createFolder(repository, "", "子目录");
        tx.executeWithoutResult(t -> installer.installSystemSettings());
        tx.executeWithoutResult(t -> installer.installSystemSettings());
        String api = "/api/v1/platform/system-settings";
        String publicApi = "/public/system-settings";
        String policy = "/api/v1/platform/file-storage-policies/system-logo";
        var admin = user("summer-user");
        var viewer = user("unassigned");
        mvc.perform(get("/api/v1/platform/authorization/navigation").with(admin))
                .andExpect(jsonPath("$.data.items[?(@.menuId == 'system-settings')].parentMenuId")
                        .value(org.hamcrest.Matchers.hasItem("system-management")));
        mvc.perform(get(publicApi)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Summer UI"));
        mvc.perform(get(publicApi + "/logo")).andExpect(status().isNoContent());
        mvc.perform(get(api)).andExpect(status().isUnauthorized());
        mvc.perform(get(api).with(viewer)).andExpect(status().isForbidden());
        mvc.perform(get(api).with(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revision").value(0))
                .andExpect(jsonPath("$.data.logoStorageConfigured").value(false));

        var image = new BufferedImage(240, 240, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xff336699);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        var logo = new MockMultipartFile("logo", "logo.png", "image/png", bytes.toByteArray());
        mvc.perform(multipart(HttpMethod.PUT, api).file(logo)
                .param("name", "控制台").param("filingInformation", "示例备案号").param("revision", "0")
                .with(viewer).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(multipart(HttpMethod.PUT, api).file(logo)
                .param("name", "控制台").param("filingInformation", "示例备案号").param("revision", "0")
                .with(admin).with(csrf())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.error.message").value(
                        "系统 Logo 存储库未配置，请先在「文件管理 → 文件存储策略」中配置"));

        String location = "{\"repositoryId\":\"" + repository + "\",\"folder\":\"子目录\",\"revision\":0}";
        mvc.perform(put(policy).with(viewer).with(csrf()).contentType("application/json").content(location))
                .andExpect(status().isForbidden());
        mvc.perform(put(policy).with(admin).with(csrf()).contentType("application/json").content(location))
                .andExpect(status().isOk());
        mvc.perform(get(api).with(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.logoStorageConfigured").value(true));
        mvc.perform(multipart(HttpMethod.PUT, api).file(logo)
                .param("name", "  ").param("filingInformation", "").param("revision", "0")
                .with(admin).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(multipart(HttpMethod.PUT, api).file(logo)
                .param("name", "控制台").param("filingInformation", "示例备案号").param("revision", "0")
                .with(admin).with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.branding.logoUrl").value(publicApi + "/logo?revision=1"));
        mvc.perform(get(publicApi)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("控制台"))
                .andExpect(jsonPath("$.data.filingInformation").value("示例备案号"))
                .andExpect(jsonPath("$.data.logoStorageConfigured").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.logoKey").doesNotHaveJsonPath());
        mvc.perform(get(publicApi + "/logo").param("revision", "1")).andExpect(status().isOk())
                .andExpect(content().contentType("image/png")).andExpect(header().string("X-Content-Type-Options", "nosniff"));
        String stored = db.queryForObject("select logo_key from summer_system_settings where id=1", String.class);
        assertThat(root.resolve("attachments").resolve(stored)).exists();
        mvc.perform(delete("/api/v1/platform/files/" + repository + "/entries").with(admin).with(csrf()).param("key", stored))
                .andExpect(status().isConflict());
        mvc.perform(multipart(HttpMethod.PUT, api)
                .param("name", "控制台").param("filingInformation", "").param("revision", "0")
                .param("removeLogo", "true").with(admin).with(csrf())).andExpect(status().isConflict());
        mvc.perform(multipart(HttpMethod.PUT, api)
                .param("name", "控制台").param("filingInformation", "").param("revision", "1")
                .param("removeLogo", "true").with(admin).with(csrf())).andExpect(status().isOk());
        mvc.perform(get(publicApi + "/logo")).andExpect(status().isNoContent());
        assertThat(root.resolve("attachments").resolve(stored)).doesNotExist();
    }
}
