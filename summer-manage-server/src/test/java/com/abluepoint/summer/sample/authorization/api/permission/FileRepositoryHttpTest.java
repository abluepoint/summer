package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.sample.persistence.JpaQueries;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.abluepoint.summer.sample.authorization.application.permission.*;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.*;
import com.abluepoint.summer.sample.storage.FileStoreManager;
import java.io.ByteArrayInputStream;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

@SpringBootTest(properties = "summer.sample.authorization.managed-bootstrap-domains=PLATFORM:platform")
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@Import(RolePermissionHttpTest.Schema.class)
class FileRepositoryHttpTest {
    @TempDir static Path root;
    @DynamicPropertySource static void storage(DynamicPropertyRegistry properties) {
        properties.add("summer.storage.root", () -> root.toString());
        properties.add("summer.sample.security.master-key", () -> "file-repository-test-key");
    }
    @MockitoBean S3Client s3;
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired JpaQueries queries;
    @Autowired ManagedInterfaceResources resources;
    @Autowired PermissionResourceAssociations associations;
    @Autowired MenuPublicationState publication;
    @Autowired PlatformTransactionManager transactions;
    @Autowired FileStoreManager files;
    @Autowired org.springframework.security.crypto.password.PasswordEncoder passwords;
    static final String API = "/api/v1/platform/file-repositories";

    @Test
    @org.springframework.test.annotation.DirtiesContext
    void createsBucketOnlyOnExplicitRequestAndVerifiesAccessBeforeRegistration() throws Exception {
        db.execute("create table if not exists summer_file_repository_install (id int primary key)");
        var installer = new PlatformDirectoryInstallation(queries, resources, associations, publication);
        new TransactionTemplate(transactions).executeWithoutResult(t -> installer.installFileRepositories());
        String existing = """
                {"name":"归档","type":"S3","path":"new-archive","accessKeyId":"test-id","secretAccessKey":"test-key"}""";
        String create = existing.replace("{", "{\"createBucket\":true,");
        mvc.perform(post(API).with(user("unassigned")).with(csrf()).contentType("application/json").content(create))
                .andExpect(status().isForbidden());
        register("{\"name\":\"本地\",\"type\":\"LOCAL\",\"path\":\"local\",\"createBucket\":true}")
                .andExpect(status().isBadRequest());
        register("{\"name\":\"归档\",\"type\":\"S3\",\"path\":\"new-archive\",\"createBucket\":true}")
                .andExpect(status().isBadRequest());
        register(create.replace("true", "null")).andExpect(status().isBadRequest());
        register(create.replace("new-archive", "127.0.0.1")).andExpect(status().isBadRequest());
        verifyNoInteractions(s3);

        var missing = S3Exception.builder().statusCode(404).build();
        var denied = S3Exception.builder().statusCode(403).build();
        var found = HeadBucketResponse.builder().build();
        when(s3.headBucket(any(HeadBucketRequest.class))).thenThrow(missing).thenReturn(found).thenThrow(denied);
        register(existing).andExpect(status().isServiceUnavailable());
        register(create).andExpect(status().isConflict());
        register(create).andExpect(status().isServiceUnavailable());
        verify(s3, never()).createBucket(any(CreateBucketRequest.class));
        assertThat(files.choices()).isEmpty();

        doThrow(missing).doThrow(denied).when(s3).headBucket(any(HeadBucketRequest.class));
        register(create).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.data.error.message").value(org.hamcrest.Matchers.containsString("存储桶已创建")));
        assertThat(files.choices()).isEmpty();
        clearInvocations(s3);
        doThrow(missing).doReturn(found).when(s3).headBucket(any(HeadBucketRequest.class));
        register(create).andExpect(status().isOk()).andExpect(jsonPath("$.data.path").value("new-archive"))
                .andExpect(jsonPath("$.data.secretAccessKey").doesNotExist());
        var calls = inOrder(s3);
        calls.verify(s3).headBucket(any(HeadBucketRequest.class));
        calls.verify(s3).createBucket(argThat((CreateBucketRequest request) -> request.bucket().equals("new-archive")
                && request.overrideConfiguration().orElseThrow().credentialsProvider().isPresent()));
        calls.verify(s3).headBucket(any(HeadBucketRequest.class));
        register(create).andExpect(status().isConflict());
        calls.verifyNoMoreInteractions();
        assertThat(files.choices()).hasSize(1);
    }

    private org.springframework.test.web.servlet.ResultActions register(String body) throws Exception {
        return mvc.perform(post(API).with(user("summer-user")).with(csrf()).contentType("application/json").content(body));
    }

    @Test
    @org.springframework.test.annotation.DirtiesContext
    void projectFileGrantsUseRepositoryPermissions() throws Exception {
        db.execute("create table if not exists summer_file_repository_install (id int primary key)");
        var installer = new PlatformDirectoryInstallation(queries, resources, associations, publication);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(t -> installer.installFileRepositories());
        tx.executeWithoutResult(t -> installer.installFileRepositories());
        var admin = user("summer-user");
        var operations = "/api/v1/platform/authorization/operations";
        mvc.perform(get(operations).param("actions", "projectFileGrants.list,projectFileGrants.options,projectFileGrants.save")
                .with(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.actions['projectFileGrants.list']").value(true))
                .andExpect(jsonPath("$.data.actions['projectFileGrants.options']").value(true))
                .andExpect(jsonPath("$.data.actions['projectFileGrants.save']").value(true));
        String id = java.util.UUID.randomUUID().toString();
        String grants = API + "/" + id + "/project-files";
        mvc.perform(get(grants).with(user("unassigned"))).andExpect(status().isForbidden());
        mvc.perform(put(grants).with(user("unassigned")).with(csrf()).contentType("application/json")
                .content("{}")).andExpect(status().isForbidden());
        mvc.perform(get(grants + "/options").with(admin)).andExpect(status().isOk());
        mvc.perform(put(grants).with(admin).with(csrf()).contentType("application/json")
                .content("{\"enterpriseId\":\"invalid/scope\",\"runtimeId\":\"" + id + "\",\"projectId\":\"" + id
                        + "\",\"expectedVersion\":0}")).andExpect(status().isBadRequest());
    }

    @Test void registrationFileLifecycleAndNavigation() throws Exception {
        db.execute("create table summer_file_repository_install (id int primary key)");
        db.update("update summer_menu_publication set published=true where publication_id='global'");
        var installer = new PlatformDirectoryInstallation(queries, resources, associations, publication);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(t -> installer.installFileRepositories());
        tx.executeWithoutResult(t -> installer.installFileRepositories());
        tx.executeWithoutResult(t -> installer.installFiles());
        tx.executeWithoutResult(t -> installer.installFiles());
        var admin = user("summer-user");
        mvc.perform(get("/api/v1/platform/authorization/navigation").with(admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[?(@.menuId == 'platform/file-repositories')].parentMenuId")
                        .value(org.hamcrest.Matchers.hasItem("platform-management-files")));
        mvc.perform(get(API).with(user("unassigned"))).andExpect(status().isForbidden());
        mvc.perform(post(API).with(admin).with(csrf()).contentType("application/json")
                .content("{\"name\":\"附件\",\"type\":\"LOCAL\",\"path\":\"attachments\"}")).andExpect(status().isOk());
        var id = files.list().getFirst().id();
        mvc.perform(post(API).with(admin).with(csrf()).contentType("application/json")
                .content("{\"name\":\"附件\",\"type\":\"LOCAL\",\"path\":\"unused\"}")).andExpect(status().isConflict());
        assertThat(root.resolve("unused")).doesNotExist();
        Files.createSymbolicLink(root.resolve("alias"), root.resolve("attachments"));
        mvc.perform(post(API).with(admin).with(csrf()).contentType("application/json")
                .content("{\"name\":\"别名\",\"type\":\"LOCAL\",\"path\":\"alias\"}")).andExpect(status().isBadRequest());
        assertThat(files.list()).hasSize(1);
        byte[] content = {1,2,3};
        String filesApi = "/api/v1/platform/files/" + id;
        mvc.perform(get("/api/v1/platform/authorization/navigation").with(admin))
                .andExpect(jsonPath("$.data.items[?(@.menuId == 'platform/files')].parentMenuId")
                        .value(org.hamcrest.Matchers.hasItem("platform-management-files")));
        mvc.perform(get(filesApi + "/entries").with(user("unassigned"))).andExpect(status().isForbidden());
        mvc.perform(post(filesApi + "/folders").param("name", "子目录").with(admin).with(csrf()))
                .andExpect(status().isOk());
        mvc.perform(get(filesApi + "/entries").with(admin)).andExpect(jsonPath("$.data[0].folder").value(true))
                .andExpect(jsonPath("$.data[0].createdBy").value("summer-user"))
                .andExpect(jsonPath("$.data[0].createdAt").isString());
        verifyResumption(filesApi, id);
        var part = new org.springframework.mock.web.MockMultipartFile("file", "样例.bin", "application/octet-stream", content);
        mvc.perform(multipart(filesApi + "/upload").file(part).param("folder","子目录").with(admin).with(csrf()))
                .andExpect(status().isOk());
        mvc.perform(multipart(filesApi + "/upload").file(part).param("folder","子目录").with(admin).with(csrf()))
                .andExpect(status().isConflict());
        mvc.perform(get(filesApi + "/entries").param("folder", "子目录").with(admin))
                .andExpect(jsonPath("$.data[0].createdBy").value("summer-user"))
                .andExpect(jsonPath("$.data[0].createdAt").isString());
        mvc.perform(get(filesApi + "/download").param("key","子目录/样例.bin").with(admin))
                .andExpect(status().isOk()).andExpect(content().bytes(content));
        mvc.perform(get(filesApi + "/download").param("key","子目录/样例.bin").param("digestOnly","true").with(admin))
                .andExpect(status().isNoContent()).andExpect(content().bytes(new byte[0]))
                .andExpect(header().string("X-Summer-SHA256", org.apache.commons.codec.digest.DigestUtils.sha256Hex(content)));
        mvc.perform(get(filesApi + "/download").param("key","子目录/样例.bin").param("digestOnly","true").with(user("unassigned")))
                .andExpect(status().isForbidden());
        mvc.perform(get(filesApi + "/download").param("key","../非法").with(admin)).andExpect(status().isBadRequest());
        mvc.perform(get(filesApi + "/entries").param("folder","缺失").with(admin)).andExpect(status().isNotFound());
        mvc.perform(delete(filesApi + "/entries").param("key","子目录/样例.bin").with(user("unassigned")).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(delete(filesApi + "/entries").param("key","子目录/").with(admin).with(csrf()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.data.error.message").value("文件夹非空，请先清空文件夹"));
        assertThat(root.resolve("attachments/子目录/样例.bin")).exists();
        mvc.perform(delete(filesApi + "/entries").param("key","子目录/样例.bin").with(admin).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.deleted").value(true));
        mvc.perform(get(filesApi + "/download").param("key","子目录/样例.bin").with(admin)).andExpect(status().isNotFound());
        mvc.perform(delete(filesApi + "/entries").param("key","子目录").with(admin).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(delete(filesApi + "/entries").param("key","../outside").with(admin).with(csrf())).andExpect(status().isBadRequest());
        assertThatThrownBy(() -> files.upload(id, "子目录", "失败", new ByteArrayInputStream(content), 4))
                .isInstanceOf(java.io.IOException.class);
        assertThat(db.queryForObject("select count(*) from summer_file_entry_creation", Integer.class)).isOne();
        mvc.perform(post(filesApi + "/folders").param("folder", "子目录").param("name","空目录").with(admin).with(csrf()))
                .andExpect(status().isOk());
        mvc.perform(delete(filesApi + "/entries").param("key","子目录/").with(admin).with(csrf()))
                .andExpect(status().isConflict());
        mvc.perform(delete(filesApi + "/entries").param("key","子目录/空目录/").with(user("unassigned")).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(delete(filesApi + "/entries").param("key","子目录/空目录/").with(admin).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.deleted").value(true));
        assertThat(root.resolve("attachments/子目录/空目录")).doesNotExist();
        assertThat(db.queryForObject("select count(*) from summer_file_entry_creation", Integer.class)).isOne();
        mvc.perform(delete(filesApi + "/entries").param("key","/").with(admin).with(csrf())).andExpect(status().isBadRequest());
        files.write(id, "archive/附件.bin", new ByteArrayInputStream(content), content.length);
        assertThatThrownBy(() -> files.write(id, "archive/附件.bin", new ByteArrayInputStream(content), 4))
                .isInstanceOf(java.io.IOException.class);
        try (var stream = files.read(id, "archive/附件.bin")) { assertThat(stream.readAllBytes()).isEqualTo(content); }
        mvc.perform(get(API).with(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].blobCount").value(1))
                .andExpect(jsonPath("$.data[0].totalSize").value(3));
        assertThatThrownBy(() -> files.delete(id, "../outside")).isInstanceOf(RuntimeException.class);
        files.delete(id, "archive/附件.bin");
        assertThat(files.list().getFirst().blobCount()).isZero();
        files.write(id, "keep", new ByteArrayInputStream(content), content.length);
        mvc.perform(delete(API + "/" + id).with(admin).with(csrf())).andExpect(status().isOk());
        assertThat(files.list()).isEmpty();
        var restored = files.register("重新登记", FileStoreManager.Type.LOCAL, "attachments");
        var restoredEntries = files.entries(restored.id(), "");
        assertThat(restoredEntries).filteredOn(entry -> entry.name().equals("子目录")).singleElement()
                .satisfies(entry -> assertThat(entry.createdBy()).isEqualTo("summer-user"));
        assertThat(restoredEntries).filteredOn(entry -> entry.name().equals("keep")).singleElement()
                .satisfies(entry -> {
                    assertThat(entry.createdBy()).isNull();
                    assertThat(entry.createdAt()).isNull();
                });
        assertThat(Files.readAllBytes(root.resolve("attachments/keep"))).isEqualTo(content);
        verifyAvatarPolicy(installer, tx, restored.id());
        verifyIdentityVerification(restored.id());
        db.execute("create table if not exists summer_platform_directory_install (id int primary key)");
        tx.executeWithoutResult(t -> installer.installPlatformUsers());
        tx.executeWithoutResult(t -> installer.installPlatformUsers());
        verifyPlatformUserReview(restored.id());
    }

    private void verifyAvatarPolicy(PlatformDirectoryInstallation installer, TransactionTemplate tx, String repository) throws Exception {
        var migration = new org.springframework.core.io.ClassPathResource("db/fixtures/mysql/V209__personal_avatar_storage.sql")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        // Hibernate already added the account columns in this fixture.
        for (String statement : migration.substring(0, migration.indexOf("ALTER TABLE")).split(";"))
            if (!statement.isBlank()) db.execute(statement);
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new org.springframework.core.io.ClassPathResource(
                "db/fixtures/mysql/V214__personal_identity_verification.sql")).execute(db.getDataSource());
        // H2 accepts one column per ALTER TABLE, unlike the production MySQL migration.
        var reviewMigration = new org.springframework.core.io.ClassPathResource(
                "db/fixtures/mysql/V215__personal_identity_review.sql")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        for (var statement : reviewMigration.replaceAll(",\\s+ADD COLUMN", "; ALTER TABLE summer_personal_identity_verification ADD COLUMN").split(";"))
            if (!statement.isBlank()) db.execute(statement);
        var iconMigration = new org.springframework.core.io.ClassPathResource("db/fixtures/mysql/V218__application_icon_storage.sql")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        for (String statement : iconMigration.substring(0, iconMigration.indexOf("ALTER TABLE")).split(";"))
            if (!statement.isBlank()) db.execute(statement);
        db.execute("drop table if exists summer_mail_template");
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new org.springframework.core.io.ClassPathResource("db/fixtures/mysql/V227__mail_accounts.sql"),
                new org.springframework.core.io.ClassPathResource("db/fixtures/mysql/V231__mail_templates.sql"),
                new org.springframework.core.io.ClassPathResource("db/fixtures/mysql/V232__mail_template_image_storage.sql"),
                new org.springframework.core.io.ClassPathResource("db/fixtures/mysql/V238__system_settings.sql"))
                .execute(db.getDataSource());
        tx.executeWithoutResult(t -> installer.installFileStoragePolicy());
        // Exercise the upgrade of an already-published policy page with only its avatar endpoint bound.
        db.update("delete from summer_file_repository_install where id in (7, 8, 9)");
        db.update("""
                delete from summer_permission_resource where resource_id in (select resource_id from summer_interface_resource
                where normalized_path in ('/api/v1/platform/file-storage-policies/identity-document',
                    '/api/v1/platform/file-storage-policies/application-icon',
                    '/api/v1/platform/file-storage-policies/mail-template-images') and http_method='PUT')
                """);
        tx.executeWithoutResult(t -> installer.installFileStoragePolicy());
        tx.executeWithoutResult(t -> installer.installFileStoragePolicy());

        String api = "/api/v1/platform/file-storage-policies";
        String avatar = "/api/v1/profile/avatar";
        var admin = user("summer-user");
        var personal = jwt().jwt(token -> token.subject("summer-user").claim("summer_identity_source", "local-user"));
        mvc.perform(get("/api/v1/platform/authorization/navigation").with(admin))
                .andExpect(jsonPath("$.data.items[?(@.menuId == 'platform/file-storage-policies')].parentMenuId")
                        .value(org.hamcrest.Matchers.hasItem("platform-management-files")));
        mvc.perform(get(api).with(user("unassigned"))).andExpect(status().isForbidden());
        mvc.perform(get(avatar).with(jwt().jwt(token -> token.subject("summer-user")))).andExpect(status().isForbidden());
        mvc.perform(get(avatar).with(personal)).andExpect(status().isNoContent());
        mvc.perform(get(api).with(admin)).andExpect(jsonPath("$.data.avatar.revision").value(0));
        String pluginFiles = api + "/plugin-attachments";
        String placement = """
                {"pluginId":"ledger","category":"asset-doc","repositoryId":"%s","folder":"子目录",
                 "pendingMinutes":15,"retentionDays":1,"revision":0}
                """.formatted(repository);
        mvc.perform(put(pluginFiles).with(user("unassigned")).with(csrf()).contentType("application/json").content(placement))
                .andExpect(status().isForbidden());
        mvc.perform(put(pluginFiles).with(admin).with(csrf()).contentType("application/json")
                .content(placement.replace("\"retentionDays\":1", "\"retentionDays\":0"))).andExpect(status().isBadRequest());
        mvc.perform(put(pluginFiles).with(admin).with(csrf()).contentType("application/json").content(placement))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        mvc.perform(put(pluginFiles).with(admin).with(csrf()).contentType("application/json").content(placement))
                .andExpect(status().isConflict());
        mvc.perform(get(api).with(admin)).andExpect(jsonPath("$.data.pluginAttachments[0].folder").value("子目录"));
        mvc.perform(delete(pluginFiles).with(admin).with(csrf()).param("pluginId","ledger")
                .param("category","asset-doc").param("revision","1")).andExpect(status().isOk());
        mvc.perform(get(api).with(admin)).andExpect(jsonPath("$.data.pluginAttachments").isEmpty());
        mvc.perform(get(api + "/repositories/" + repository + "/folders").with(admin))
                .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.hasItem("子目录")));
        byte[] png = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+j2UsAAAAASUVORK5CYII=");
        var image = new org.springframework.mock.web.MockMultipartFile("file", "example.png", "image/png", png);
        mvc.perform(multipart(avatar).file(image).with(personal).with(csrf())).andExpect(status().isConflict());

        String policy = "{\"repositoryId\":\"" + repository + "\",\"folder\":\"子目录\",\"revision\":0}";
        mvc.perform(put(api + "/mail-template-images").with(user("unassigned")).with(csrf()).contentType("application/json").content(policy))
                .andExpect(status().isForbidden());
        mvc.perform(put(api + "/mail-template-images").with(admin).with(csrf()).contentType("application/json").content(policy))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        mvc.perform(put(api + "/mail-template-images").with(admin).with(csrf()).contentType("application/json").content(policy))
                .andExpect(status().isConflict());
        mvc.perform(get(api).with(admin)).andExpect(jsonPath("$.data.mailTemplateImages.folder").value("子目录"));
        mvc.perform(put(api + "/application-icon").with(user("unassigned")).with(csrf()).contentType("application/json").content(policy))
                .andExpect(status().isForbidden());
        mvc.perform(put(api + "/application-icon").with(admin).with(csrf()).contentType("application/json").content(policy))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        mvc.perform(put(api + "/application-icon").with(admin).with(csrf()).contentType("application/json").content(policy))
                .andExpect(status().isConflict());
        mvc.perform(get(api).with(admin)).andExpect(jsonPath("$.data.applicationIcon.folder").value("子目录"));
        mvc.perform(put(api + "/avatar").with(user("unassigned")).with(csrf()).contentType("application/json").content(policy))
                .andExpect(status().isForbidden());
        mvc.perform(put(api + "/avatar").with(admin).with(csrf()).contentType("application/json")
                .content(policy.replace("子目录", "../outside"))).andExpect(status().isBadRequest());
        mvc.perform(put(api + "/avatar").with(admin).with(csrf()).contentType("application/json").content(policy))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        mvc.perform(put(api + "/avatar").with(admin).with(csrf()).contentType("application/json").content(policy))
                .andExpect(status().isConflict());
        mvc.perform(delete(API + "/" + repository).with(admin).with(csrf())).andExpect(status().isConflict());
        var fake = new org.springframework.mock.web.MockMultipartFile("file", "fake.png", "image/png", new byte[]{1, 2, 3});
        mvc.perform(multipart(avatar).file(fake).with(personal).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(multipart(avatar).file(image).with(personal).with(csrf())).andExpect(status().isOk());
        var stored = files.entries(repository, "子目录").getFirst().name();
        assertThat(root.resolve("attachments/子目录").resolve(stored)).hasBinaryContent(png);
        verifyPersonalProfile();
        mvc.perform(get(avatar).with(personal)).andExpect(status().isOk()).andExpect(content().bytes(png));
        mvc.perform(put(api + "/avatar").with(admin).with(csrf()).contentType("application/json")
                .content(policy.replace("子目录", "").replace("\"revision\":0", "\"revision\":1"))).andExpect(status().isOk());
        mvc.perform(get(avatar).with(personal)).andExpect(status().isOk())
                .andExpect(content().contentType("image/png")).andExpect(content().bytes(png));
        mvc.perform(multipart(avatar).file(image).with(personal).with(csrf())).andExpect(status().isOk());
        assertThat(root.resolve("attachments/子目录").resolve(stored)).doesNotExist();
        var replacement = files.entries(repository, "").stream().map(FileStoreManager.Entry::name)
                .filter(name -> name.startsWith("avatar-")).findFirst().orElseThrow();
        mvc.perform(delete(avatar).with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(delete(avatar).with(jwt().jwt(token -> token.subject("summer-user"))).with(csrf()))
                .andExpect(status().isForbidden());
        var other = jwt().jwt(token -> token.subject("ordinary-profile").claim("summer_identity_source", "local-user"));
        mvc.perform(delete(avatar).with(other).with(csrf())).andExpect(status().isForbidden());
        db.update("update summer_auth_user set active=true where username='ordinary-profile'");
        mvc.perform(delete(avatar).with(other).with(csrf())).andExpect(status().isOk());
        mvc.perform(get(avatar).with(personal)).andExpect(status().isOk()).andExpect(content().bytes(png));
        mvc.perform(multipart(avatar).file(image).with(other).with(csrf())).andExpect(status().isOk());
        mvc.perform(delete(avatar).with(personal).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.deleted").value(true));
        assertThat(root.resolve("attachments").resolve(replacement)).doesNotExist();
        mvc.perform(get(avatar).with(personal)).andExpect(status().isNoContent());
        mvc.perform(get(avatar).with(other)).andExpect(status().isOk()).andExpect(content().bytes(png));
        mvc.perform(delete(avatar).with(personal).with(csrf())).andExpect(status().isOk());
        mvc.perform(delete(avatar).with(other).with(csrf())).andExpect(status().isOk());
        assertThat(files.entries(repository, "")).noneMatch(entry -> entry.name().startsWith("avatar-"));
    }

    private void verifyIdentityVerification(String repository) throws Exception {
        String policy = "/api/v1/platform/file-storage-policies";
        String api = "/api/v1/profile/identity-verification";
        var admin = user("summer-user");
        var applicant = jwt().jwt(token -> token.subject("ordinary-profile").claim("summer_identity_source", "local-user"));
        var other = jwt().jwt(token -> token.subject("summer-user").claim("summer_identity_source", "local-user"));
        byte[] portrait = documentImage(0x446699);
        byte[] emblem = documentImage(0xbb7766);
        var front = new org.springframework.mock.web.MockMultipartFile("portrait", "sample-a.png", "image/png", portrait);
        var back = new org.springframework.mock.web.MockMultipartFile("emblem", "sample-b.png", "image/png", emblem);
        mvc.perform(get(api)).andExpect(status().isUnauthorized());
        mvc.perform(get(api).with(jwt().jwt(token -> token.subject("ordinary-profile")))).andExpect(status().isForbidden());
        mvc.perform(get(api).with(applicant)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("NOT_SUBMITTED"))
                .andExpect(jsonPath("$.data.submissionAvailable").value(false));
        mvc.perform(multipart(api).file(front).file(back).with(applicant).with(csrf())).andExpect(status().isConflict());
        String location = "{\"repositoryId\":\"" + repository + "\",\"folder\":\"子目录\",\"revision\":0}";
        mvc.perform(put(policy + "/identity-document").with(user("unassigned")).with(csrf())
                .contentType("application/json").content(location)).andExpect(status().isForbidden());
        mvc.perform(put(policy + "/identity-document").with(admin).with(csrf()).contentType("application/json").content(location))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        mvc.perform(put(policy + "/identity-document").with(admin).with(csrf()).contentType("application/json").content(location))
                .andExpect(status().isConflict());
        mvc.perform(get(policy).with(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.identityDocument.folder").value("子目录"))
                .andExpect(jsonPath("$.data.avatar.folder").value(""));
        mvc.perform(multipart(api).file(front).with(applicant).with(csrf())).andExpect(status().isBadRequest());
        var duplicate = new org.springframework.mock.web.MockMultipartFile("emblem", "same.png", "image/png", portrait);
        mvc.perform(multipart(api).file(front).file(duplicate).with(applicant).with(csrf())).andExpect(status().isBadRequest());
        var invalid = new org.springframework.mock.web.MockMultipartFile("emblem", "broken.png", "image/png", new byte[]{1});
        mvc.perform(multipart(api).file(front).file(invalid).with(applicant).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(multipart(api).file(front).file(back).with(applicant).with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING")).andExpect(jsonPath("$.data.submittedAt").isString());
        mvc.perform(get(api).with(applicant)).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.portraitKey").doesNotHaveJsonPath());
        mvc.perform(get(api).with(other)).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("NOT_SUBMITTED"));
        mvc.perform(multipart(api).file(front).file(back).with(applicant).with(csrf())).andExpect(status().isOk());
        assertThat(db.queryForObject("select count(*) from summer_personal_identity_verification", Integer.class)).isEqualTo(1);
        String storedFront = db.queryForObject("select portrait_key from summer_personal_identity_verification", String.class);
        String storedBack = db.queryForObject("select emblem_key from summer_personal_identity_verification", String.class);
        assertThat(root.resolve("attachments").resolve(storedFront)).hasBinaryContent(portrait);
        assertThat(root.resolve("attachments").resolve(storedBack)).hasBinaryContent(emblem);
        assertThat(files.entries(repository, "子目录")).isEmpty();
        String file = "/api/v1/platform/files/" + repository;
        mvc.perform(get(file + "/download").param("key", storedFront).with(admin)).andExpect(status().isForbidden());
        mvc.perform(delete(file + "/entries").param("key", storedFront).with(admin).with(csrf())).andExpect(status().isBadRequest());
    }

    private void verifyPlatformUserReview(String repository) throws Exception {
        var read = new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_platform.capabilities.read");
        var write = new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_platform.capabilities.write");
        var admin = jwt().jwt(token -> token.subject("summer-user").claim("summer_identity_source", "local-user")
                .claim("scope", java.util.List.of("platform.capabilities.read", "platform.capabilities.write"))).authorities(read, write);
        var readOnly = jwt().jwt(token -> token.subject("summer-user").claim("scope", "platform.capabilities.read")).authorities(read);
        var applicant = jwt().jwt(token -> token.subject("ordinary-profile").claim("summer_identity_source", "local-user")
                .claim("scope", "platform.capabilities.read")).authorities(read);
        String platform = "/api/v1/platform/users";
        String managed = platform + "/ordinary-profile";
        String review = managed + "/identity-verification";
        String own = "/api/v1/profile/identity-verification";
        String original = db.queryForObject("select portrait_key from summer_personal_identity_verification", String.class);
        String submittedAt = db.queryForObject("select submitted_at from summer_personal_identity_verification",
                java.sql.Timestamp.class).toInstant().toString();
        String file = "/api/v1/platform/files/" + repository;
        mvc.perform(get(file + "/entries").param("folder", "子目录").with(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[*].identityDocument", org.hamcrest.Matchers.contains(true, true)))
                .andExpect(jsonPath("$.data[*].createdAt", org.hamcrest.Matchers.contains(submittedAt, submittedAt)));
        mvc.perform(get(file + "/download").param("key", original).with(admin))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().bytes(documentImage(0x446699)));
        mvc.perform(delete(file + "/entries").param("key", original).with(admin).with(csrf()))
                .andExpect(status().isBadRequest());

        String role = db.queryForObject("""
                select role_id from summer_role_permission
                where domain_key='PLATFORM:platform' and permission_id='platform-users-identity-read'
                """, String.class);
        db.update("""
                delete from summer_role_permission where domain_key='PLATFORM:platform' and role_id=?
                  and permission_id='platform-users-identity-read'
                """, role);
        try {
            mvc.perform(get(file + "/entries").param("folder", "子目录").with(admin))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
            mvc.perform(get(file + "/download").param("key", original).with(admin))
                    .andExpect(status().isForbidden());
            mvc.perform(get(file + "/download").param("key", "keep").with(admin))
                    .andExpect(status().isOk());
        } finally {
            db.update("""
                    insert into summer_role_permission(domain_key,role_id,permission_id)
                    values ('PLATFORM:platform', ?, 'platform-users-identity-read')
                    """, role);
        }

        String operations = "/api/v1/platform/authorization/operations";
        mvc.perform(get(operations).with(admin)
                        .param("actions", "identity.platform.identityQueue", "identity.platform.approveIdentity"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.actions['identity.platform.identityQueue']").value(true))
                .andExpect(jsonPath("$.data.actions['identity.platform.approveIdentity']").value(true));
        mvc.perform(get(operations).with(readOnly)
                        .param("actions", "identity.platform.identityQueue", "identity.platform.approveIdentity"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.actions['identity.platform.identityQueue']").value(true))
                .andExpect(jsonPath("$.data.actions['identity.platform.approveIdentity']").value(false));

        mvc.perform(get(platform + "/identity-verification").with(applicant)).andExpect(status().isForbidden());
        mvc.perform(get(review + "/1/documents/portrait").with(applicant)).andExpect(status().isForbidden());
        mvc.perform(get(review).with(readOnly)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revision").value(1))
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.portraitKey").doesNotHaveJsonPath());
        mvc.perform(get(review + "/1/documents/portrait").with(admin)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().bytes(documentImage(0x446699)));
        mvc.perform(get(review + "/1/documents/emblem").with(admin)).andExpect(status().isOk())
                .andExpect(content().bytes(documentImage(0xbb7766)));
        mvc.perform(get(review + "/1/documents/invalid").with(admin)).andExpect(status().isBadRequest());

        mvc.perform(put(managed + "/profile").with(admin).with(csrf()).contentType("application/json").content("""
                {"nickname":"管理端编辑","region":"中国","location":null,"address":null,"bio":null}
                """)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/profile").with(applicant)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.details.nickname").value("管理端编辑"));
        mvc.perform(put(managed + "/contacts").with(admin).with(csrf()).contentType("application/json").content("""
                {"securityPhone":"+12025550100","securityEmail":"fixture@example.test"}
                """)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/profile/security-contacts").with(applicant)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.securityEmail").value("fixture@example.test"));

        byte[] avatar = documentImage(0x446699);
        var avatarPart = new org.springframework.mock.web.MockMultipartFile("file", "avatar.png", "image/png", avatar);
        mvc.perform(multipart(managed + "/avatar").file(avatarPart).with(admin).with(csrf())).andExpect(status().isOk());
        mvc.perform(get("/api/v1/profile/avatar").with(applicant)).andExpect(status().isOk())
                .andExpect(content().bytes(avatar));
        mvc.perform(delete(managed + "/avatar").with(admin).with(csrf())).andExpect(status().isOk());
        mvc.perform(get("/api/v1/profile/avatar").with(applicant)).andExpect(status().isNoContent());

        String rejection = """
                {"revision":1,"rejectionReason":"请重新拍摄人像面"}
                """;
        mvc.perform(post(review + "/reject").with(readOnly).with(csrf()).contentType("application/json").content(rejection))
                .andExpect(status().isForbidden());
        mvc.perform(post(review + "/reject").with(admin).with(csrf()).contentType("application/json").content(rejection))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("REJECTED"));
        mvc.perform(get(own).with(applicant)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submissionAvailable").value(true))
                .andExpect(jsonPath("$.data.rejectionReason").value("请重新拍摄人像面"));
        var front = new org.springframework.mock.web.MockMultipartFile("portrait", "front.png", "image/png", documentImage(0x112233));
        var back = new org.springframework.mock.web.MockMultipartFile("emblem", "back.png", "image/png", documentImage(0x445566));
        mvc.perform(multipart(own).file(front).file(back).with(applicant).with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING"));
        assertThat(root.resolve("attachments").resolve(original)).doesNotExist();
        assertThat(files.entries(repository, "子目录")).isEmpty();
        mvc.perform(get(review + "/1/documents/portrait").with(admin)).andExpect(status().isConflict());
        mvc.perform(post(review + "/reject").with(admin).with(csrf()).contentType("application/json").content(rejection))
                .andExpect(status().isConflict());

        // Synthetic identifier with a reserved placeholder address code and a valid checksum.
        String prefix = "00000019900101001";
        int[] weights = {7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2};
        int sum = java.util.stream.IntStream.range(0, 17).map(i -> (prefix.charAt(i) - '0') * weights[i]).sum();
        String number = prefix + "10X98765432".charAt(sum % 11);
        String approval = """
                {"revision":2,"legalName":"示例用户","identityBirthDate":"1990-01-01",
                 "identityNumber":"%s","identityAddress":"示例地址"}
                """.formatted(number);
        mvc.perform(post(review + "/approve").with(admin).with(csrf()).contentType("application/json")
                .content(approval.replace("1990-01-01", "1990-01-02"))).andExpect(status().isBadRequest());
        mvc.perform(post(review + "/approve").with(admin).with(csrf()).contentType("application/json").content(approval))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("APPROVED"))
                .andExpect(jsonPath("$.data.legalName").value("示例用户"))
                .andExpect(jsonPath("$.data.identityBirthDate").value("1990-01-01"))
                .andExpect(jsonPath("$.data.identityNumber").value(number))
                .andExpect(jsonPath("$.data.identityAddress").value("示例地址"));
        mvc.perform(post(review + "/approve").with(admin).with(csrf()).contentType("application/json").content(approval))
                .andExpect(status().isConflict());
        mvc.perform(get(own).with(applicant)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"))
                .andExpect(jsonPath("$.data.submissionAvailable").value(false))
                .andExpect(jsonPath("$.data.identityNumber").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.maskedIdentityNumber").value("**************" + number.substring(14)));
        mvc.perform(multipart(own).file(front).file(back).with(admin).with(csrf())).andExpect(status().isOk());
        mvc.perform(post(platform + "/summer-user/identity-verification/reject").with(admin).with(csrf())
                .contentType("application/json").content(rejection)).andExpect(status().isForbidden());
        String replacement = java.util.UUID.randomUUID().toString();
        mvc.perform(post(managed + "/password").with(admin).with(csrf()).contentType("application/json")
                .content("{\"newPassword\":\"" + replacement + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.changed").value(true));
        assertThat(passwords.matches(replacement, db.queryForObject(
                "select password_hash from summer_auth_user where username='ordinary-profile'", String.class))).isTrue();
        assertThat(db.queryForObject("select credential_revision from summer_auth_user where username='ordinary-profile'",
                String.class)).isNotBlank();
        assertThat(db.queryForList("select decision from summer_personal_identity_review_event order by submission_revision",
                String.class)).containsExactly("REJECTED", "APPROVED");
    }

    private static byte[] documentImage(int color) throws Exception {
        var image = new java.awt.image.BufferedImage(32, 20, java.awt.image.BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, color);
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }

    private void verifyPersonalProfile() throws Exception {
        String api = "/api/v1/profile";
        String write = """
                {"nickname":"个人昵称","region":"中国",
                 "location":"北京","address":"联系地址","bio":"个人简介"}
                """;
        String clear = """
                {"nickname":null,"region":null,"location":null,"address":null,"bio":null}
                """;
        db.update("""
                insert into summer_auth_user (username,password_hash,active,security_email_verified,two_step_email_enabled,created_at,updated_at)
                values ('ordinary-profile','unused',true,false,false,current_timestamp,current_timestamp)
                """);
        var personal = jwt().jwt(token -> token.subject("ordinary-profile").claim("summer_identity_source", "local-user"));
        var bootstrap = jwt().jwt(token -> token.subject("summer-user").claim("summer_identity_source", "local-user"));
        mvc.perform(get(api)).andExpect(status().isUnauthorized());
        mvc.perform(get(api).with(jwt().jwt(token -> token.subject("ordinary-profile"))))
                .andExpect(status().isForbidden());
        mvc.perform(get(api).with(personal)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.username").value("ordinary-profile"))
                .andExpect(jsonPath("$.data.createdAt").isString())
                .andExpect(jsonPath("$.data.details").doesNotExist());
        mvc.perform(put(api).with(personal).with(csrf()).contentType("application/json")
                .content(write.replace("\"nickname\":", "\"email\":\"retired@example.test\",\"nickname\":")))
                .andExpect(status().isBadRequest());
        mvc.perform(put(api).with(personal).with(csrf()).contentType("application/json")
                .content(write.replace("个人昵称", "a".repeat(201))))
                .andExpect(status().isBadRequest());
        mvc.perform(put(api).with(personal).with(csrf()).contentType("application/json")
                .content(write.replace("\"nickname\"", "\"username\"")))
                .andExpect(status().isBadRequest());
        mvc.perform(put(api).with(personal).with(csrf()).contentType("application/json").content(write))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.details.nickname").value("个人昵称"));
        mvc.perform(get(api).with(personal)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.details.email").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.details.region").value("中国"))
                .andExpect(jsonPath("$.data.details.location").value("北京"))
                .andExpect(jsonPath("$.data.details.address").value("联系地址"))
                .andExpect(jsonPath("$.data.details.bio").value("个人简介"));
        mvc.perform(get(api).with(bootstrap)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.details").doesNotExist());
        mvc.perform(put(api).with(bootstrap).with(csrf()).contentType("application/json").content(write))
                .andExpect(status().isOk());
        mvc.perform(put(api).with(personal).with(csrf()).contentType("application/json").content(clear))
                .andExpect(status().isOk());
        mvc.perform(get(api).with(personal)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.details.nickname").doesNotExist());
        db.update("update summer_auth_user set active=false where username='ordinary-profile'");
        mvc.perform(get(api).with(personal)).andExpect(status().isForbidden());
        mvc.perform(put(api).with(personal).with(csrf()).contentType("application/json").content(write))
                .andExpect(status().isForbidden());
    }

    private void verifyResumption(String api, String repo) throws Exception {
        String session = "12ab".repeat(8);
        var actor = user("summer-user");
        var probe = chunk(api, session, "续传.bin", 5, null, new byte[0]);
        mvc.perform(probe.with(user("unassigned")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(probe.with(actor).with(csrf())).andExpect(status().isOk())
                .andExpect(header().string("Upload-Offset", "0")).andExpect(jsonPath("$.data.uploaded").value(false));
        var first = chunk(api, session, "续传.bin", 5, 0L, new byte[]{1,2,3});
        mvc.perform(first.with(actor).with(csrf())).andExpect(header().string("Upload-Offset", "3"));
        assertThat(files.entries(repo, "")).noneMatch(e -> e.name().equals("续传.bin"));
        mvc.perform(probe.with(actor).with(csrf())).andExpect(header().string("Upload-Offset", "3"));
        mvc.perform(first.with(actor).with(csrf())).andExpect(header().string("Upload-Offset", "3"));
        mvc.perform(chunk(api, session, "续传.bin", 5, 4L, new byte[]{5}).with(actor).with(csrf()))
                .andExpect(header().string("Upload-Offset", "3"));
        mvc.perform(chunk(api, session, "续传.bin", 5, 3L, new byte[]{4,5}).with(actor).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.uploaded").value(true));
        mvc.perform(probe.with(actor).with(csrf())).andExpect(header().string("Upload-Offset", "5"))
                .andExpect(jsonPath("$.data.uploaded").value(true));
        mvc.perform(get(api + "/download").param("key","续传.bin").with(actor))
                .andExpect(content().bytes(new byte[]{1,2,3,4,5}));
        mvc.perform(chunk(api, "ab".repeat(16), "续传.bin", 5, null, new byte[0]).with(actor).with(csrf()))
                .andExpect(status().isConflict());
        // The initial probe contains no bytes, even when the complete file exceeds a multipart request.
        long limit = 2L << 30;
        mvc.perform(chunk(api, session, "大文件.apk", limit, null, new byte[0]).with(actor).with(csrf()))
                .andExpect(status().isOk()).andExpect(header().string("Upload-Offset", "0"))
                .andExpect(jsonPath("$.data.uploaded").value(false));
        mvc.perform(chunk(api, session, "大文件.apk", limit, 0L, new byte[]{1}).with(actor).with(csrf()))
                .andExpect(status().isOk()).andExpect(header().string("Upload-Offset", "1"))
                .andExpect(jsonPath("$.data.uploaded").value(false));
        mvc.perform(chunk(api, session, "过大", limit + 1, null, new byte[0]).with(actor).with(csrf()))
                .andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.code").value(10001));
        mvc.perform(chunk(api, session, "过大", limit + 1, 0L, new byte[]{1}).with(actor).with(csrf()))
                .andExpect(status().isPayloadTooLarge());
        mvc.perform(chunk(api, session, "空文件", 0, 0L, new byte[0]).with(actor).with(csrf()))
                .andExpect(jsonPath("$.data.uploaded").value(true));
        mvc.perform(chunk(api, session, "越界", 2, 1L, new byte[]{1,2}).with(actor).with(csrf()))
                .andExpect(status().isBadRequest());
        files.delete(repo, "续传.bin");
        files.delete(repo, "空文件");
    }

    private static org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder chunk(
            String api, String session, String name, long size, Long offset, byte[] bytes) {
        var request = multipart(api + "/upload").file(new org.springframework.mock.web.MockMultipartFile(
                "file", name, "application/octet-stream", bytes)).param("uploadId", session).param("size", Long.toString(size));
        return offset == null ? request : request.param("offset", offset.toString());
    }
}
