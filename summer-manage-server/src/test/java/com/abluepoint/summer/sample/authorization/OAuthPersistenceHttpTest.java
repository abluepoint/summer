package com.abluepoint.summer.sample.authorization;

import com.abluepoint.summer.security.autoconfigure.storage.SummerAuthorizationStore;
import com.abluepoint.summer.security.autoconfigure.storage.SummerConsentStore;
import com.abluepoint.summer.security.autoconfigure.storage.SummerOAuthClientStore;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsent;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "summer.security.storage.oauth-client=jdbc",
        "summer.security.storage.authorization=jdbc",
        "summer.security.storage.consent=jdbc",
        "summer.sample.security.master-key=oauth-management-test-only"
})
@AutoConfigureMockMvc
@org.springframework.context.annotation.Import(CurrentManagedAuthorizationTestFixture.class)
class OAuthPersistenceHttpTest {
    @Autowired MockMvc mockMvc;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    org.springframework.data.redis.core.StringRedisTemplate redis;
    @Autowired CurrentManagedAuthorizationTestFixture managed;
    @Autowired JdbcTemplate jdbc;
    @Autowired SummerOAuthClientStore clients;
    @Autowired SummerAuthorizationStore authorizations;
    @Autowired SummerConsentStore consents;
    @Autowired com.abluepoint.summer.sample.storage.FileStoreManager files;
    @Autowired com.abluepoint.summer.sample.storage.FileStoragePolicies storagePolicies;
    @org.junit.jupiter.api.io.TempDir static java.nio.file.Path storageRoot;
    static HttpServer upstream;
    static final AtomicInteger inventoryUpgradeProbes = new AtomicInteger();
    static final AtomicInteger inventoryWrites = new AtomicInteger();

    @org.springframework.test.context.DynamicPropertySource
    static void storage(org.springframework.test.context.DynamicPropertyRegistry properties) throws IOException {
        properties.add("summer.storage.root", () -> storageRoot.toString());
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                if ("HEAD".equals(exchange.getRequestMethod())) {
                    if ("/inventory/".equals(path) && "h2c".equals(exchange.getRequestHeaders().getFirst("Upgrade"))) {
                        inventoryUpgradeProbes.incrementAndGet();
                        try {
                            Thread.sleep(2500);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                        return;
                    }
                    exchange.sendResponseHeaders(204, -1);
                    return;
                }
                if ("/inventory/confirm".equals(path) && "POST".equals(exchange.getRequestMethod())) {
                    inventoryWrites.incrementAndGet();
                }
                if (path.endsWith("/redirect")) {
                    exchange.getResponseHeaders().set("Location", "/inventory/orders?id=2");
                    exchange.sendResponseHeaders(302, -1);
                } else if (path.endsWith("/outside")) {
                    exchange.getResponseHeaders().set("Location", "https://outside.example/");
                    exchange.sendResponseHeaders(302, -1);
                } else {
                    var headers = exchange.getRequestHeaders();
                    if (headers.containsKey("Cookie") || headers.containsKey("Authorization")) {
                        exchange.sendResponseHeaders(500, -1);
                        return;
                    }
                    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    if (!body.isEmpty() && !Integer.toString(body.getBytes(StandardCharsets.UTF_8).length)
                            .equals(headers.getFirst("Content-Length"))) {
                        exchange.sendResponseHeaders(411, -1);
                        return;
                    }
                    byte[] response = (exchange.getRequestMethod() + " " + exchange.getRequestURI()
                            + " " + headers.getFirst("X-Forwarded-Prefix") + " " + body).stripTrailing().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "text/plain");
                    exchange.getResponseHeaders().set("Set-Cookie", "SESSION=upstream; Path=/");
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                }
            }
        });
        upstream.start();
    }

    @AfterAll
    static void stopUpstream() {
        if (upstream != null) upstream.stop(0);
    }

    private static String upstreamOrigin() {
        return "http://127.0.0.1:" + upstream.getAddress().getPort();
    }
    @org.springframework.beans.factory.annotation.Value("${summer.security.authorization-server.user.password}")
    String loginPassword;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    com.abluepoint.summer.security.audit.SecurityAuditLogger audit;

    @BeforeEach
    void createJdbcSchema() throws Exception {
        // Hibernate creates the H2 schema without the defaults from V234 and V235.
        jdbc.execute("alter table summer_auth_user alter column security_email_verified set default false");
        jdbc.execute("alter table summer_auth_user alter column two_step_email_enabled set default false");
        managed.grant(com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.platform(), "user", "security.oauth-client.read", "security.oauth-client.write");
        if (jdbc.queryForObject("select count(*) from summer_permission where domain_key='PLATFORM:platform' and permission_id='application-api-profile'", Integer.class) == 0) {
            jdbc.update("insert into summer_permission_group values ('PLATFORM:platform','application-api',null,'应用接口',0,1)");
            jdbc.update("insert into summer_permission_identity values ('PLATFORM:platform','application-api-profile','application-api-profile','INTERFACE')");
            jdbc.update("insert into summer_permission values ('PLATFORM:platform','application-api-profile','application-api-profile','读取企业应用资料',null,'INTERFACE','AUTHORIZED','application-api','ACTIVE',1)");
            jdbc.update("insert into summer_permission_resource values ('PLATFORM:platform','application-api-profile','INTERFACE',?)", applicationProfileResource());
        }
        jdbc.execute("create table if not exists oauth2_registered_client (id varchar(100) primary key, client_id varchar(100) unique not null, client_id_issued_at timestamp(6) not null, client_secret varchar(200), client_secret_expires_at timestamp(6), client_name varchar(200) not null, client_authentication_methods varchar(1000) not null, authorization_grant_types varchar(1000) not null, redirect_uris varchar(2000), post_logout_redirect_uris varchar(2000), scopes varchar(1000) not null, client_settings varchar(2000) not null, token_settings varchar(2000) not null)");
        jdbc.execute("create table if not exists oauth2_authorization_consent (registered_client_id varchar(100) not null, principal_name varchar(200) not null, authorities varchar(1000) not null, primary key (registered_client_id, principal_name))");
        jdbc.execute("create table if not exists summer_oauth_client_status (client_id varchar(100) primary key, status varchar(20) not null, version integer not null, updated_at timestamp(6) not null)");
        String authorizationTable = new ClassPathResource("db/fixtures/mysql/V24__oauth2_persistent_storage.sql")
                .getContentAsString(StandardCharsets.UTF_8).split(";")[1]
                .replaceAll("(?m)^    INDEX .*\\R", "").replace(",\n)", "\n)").replace(" ENGINE = InnoDB", "");
        jdbc.execute(authorizationTable);
        jdbc.execute(new ClassPathResource("db/fixtures/mysql/V216__application_connections.sql")
                .getContentAsString(StandardCharsets.UTF_8).replace("CREATE TABLE", "CREATE TABLE IF NOT EXISTS"));
        if (jdbc.queryForObject("select count(*) from information_schema.columns where upper(table_name)='SUMMER_APPLICATION_CONNECTION' and upper(column_name)='PROFILE_VERSION'", Integer.class) == 0) {
            String profileMigration = new ClassPathResource("db/fixtures/mysql/V217__separate_application_profiles.sql")
                    .getContentAsString(StandardCharsets.UTF_8);
            for (String statement : profileMigration.split(";")) if (!statement.isBlank()) jdbc.execute(statement);
        }
        if (jdbc.queryForObject("select count(*) from information_schema.columns where upper(table_name)='SUMMER_APPLICATION_CONNECTION' and upper(column_name)='ICON_KEY'", Integer.class) == 0) {
            new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new ClassPathResource(
                    "db/fixtures/mysql/V218__application_icon_storage.sql")).execute(jdbc.getDataSource());
        }
        if (jdbc.queryForObject("select count(*) from information_schema.columns where upper(table_name)='SUMMER_APPLICATION_CONNECTION' and upper(column_name)='DELETED_AT'", Integer.class) == 0) {
            new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new ClassPathResource(
                    "db/fixtures/mysql/V219__application_profile_deletion.sql")).execute(jdbc.getDataSource());
        }
        if (jdbc.queryForObject("select count(*) from information_schema.columns where upper(table_name)='SUMMER_APPLICATION_CONNECTION' and upper(column_name)='SERVICE_URL'", Integer.class) == 0) {
            new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new ClassPathResource(
                    "db/fixtures/mysql/V220__application_service_url.sql")).execute(jdbc.getDataSource());
        }
        if (jdbc.queryForObject("select count(*) from information_schema.columns where upper(table_name)='SUMMER_APPLICATION_CONNECTION' and upper(column_name)='CLIENT_SECRET_CIPHERTEXT'", Integer.class) == 0) {
            new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new ClassPathResource(
                    "db/fixtures/mysql/V221__application_management_settings.sql")).execute(jdbc.getDataSource());
        }
        if (jdbc.queryForObject("select count(*) from information_schema.columns where upper(table_name)='SUMMER_APPLICATION_CONNECTION' and upper(column_name)='SERVICE_PATH'", Integer.class) == 0) {
            new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new ClassPathResource(
                    "db/fixtures/mysql/V237__application_service_path.sql")).execute(jdbc.getDataSource());
        }
        if (jdbc.queryForObject("select count(*) from information_schema.columns where upper(table_name)='SUMMER_APPLICATION_CONNECTION' and upper(column_name)='ENTERPRISE_ID'", Integer.class) == 1)
            jdbc.execute("alter table summer_application_connection rename column enterprise_id to tenant_id");
        jdbc.update("delete from oauth2_authorization");
        jdbc.update("delete from summer_application_permission");
        jdbc.update("delete from summer_application_connection");
        jdbc.update("update summer_application_icon_storage_policy set repository_id=null, folder='', revision=0");
        jdbc.update("delete from oauth2_authorization_consent");
        jdbc.update("delete from oauth2_registered_client");
        jdbc.update("delete from summer_oauth_client_status");
    }

    @Test
    void reusesLoginAndForwardsOnlyLiveEnterpriseMembers() throws Exception {
        seedEnterprises();
        var enterprise = com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.tenant("app-enterprise");
        managed.activeUser(enterprise, "summer-user");
        managed.activeUser(enterprise, "proxy-tenant-only");
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/security/applications")
                        .param("accessType", "PROXY").param("name", "Inventory").param("description", "Inventory app")
                        .param("servicePath", "/apps/inventory").param("serviceUrl", upstreamOrigin() + "/inventory")
                        .with(manager("proxy-tenant-only", "app-enterprise")))
                .andExpect(status().isForbidden());
        var create = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/security/applications")
                .param("accessType", "PROXY").param("name", "Inventory").param("description", "Inventory app")
                .param("servicePath", "/apps/inventory").param("serviceUrl", upstreamOrigin() + "/inventory").with(manager());
        var created = mockMvc.perform(create).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.clientId").doesNotExist()).andReturn();
        mockMvc.perform(create).andExpect(status().isConflict());
        String id = json(created, "$.data.applicationId");
        mockMvc.perform(get("/api/security/oauth-clients").with(manager()))
                .andExpect(jsonPath("$.data.applications[0].servicePath").value("/apps/inventory"))
                .andExpect(jsonPath("$.data.applications[0].proxyProtocol").doesNotExist());
        mockMvc.perform(post("/api/security/applications/{id}/credentials/rotate", id).param("version", "1").with(manager()))
                .andExpect(status().isBadRequest());

        var url = URI.create("http://127.0.0.1:8080/apps/inventory/orders?id=1");
        var internal = URI.create("http://127.0.0.1:18080/apps/inventory/orders?id=1");
        var challenge = mockMvc.perform(get(internal)).andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", "http://127.0.0.1:5173/login")).andReturn();
        mockMvc.perform(get(url).header("Authorization", "Bearer synthetic-not-a-session"))
                .andExpect(status().is3xxRedirection());
        var session = (org.springframework.mock.web.MockHttpSession) challenge.getRequest().getSession(false);
        mockMvc.perform(post("/login").session(session).param("username", "summer-user")
                        .param("password", loginPassword).with(SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(header().string("Location", url.toString()));
        mockMvc.perform(post("/apps/inventory/confirm").session(session).header("Origin", "http://127.0.0.1:8080")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":2}"))
                .andExpect(status().isOk()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string("POST /inventory/confirm /apps/inventory {\"quantity\":2}"));
        mockMvc.perform(get("/api/security/oauth-clients").with(manager()))
                .andExpect(jsonPath("$.data.applications[0].proxyProtocol").value("HTTP_1_1"));
        mockMvc.perform(get(url).session(session).header("Cookie", "SESSION=synthetic")
                        .header("Authorization", "Bearer synthetic").header("X-Forwarded-Prefix", "/untrusted"))
                .andExpect(status().isOk()).andExpect(header().doesNotExist("Set-Cookie"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string("GET /inventory/orders?id=1 /apps/inventory"));
        mockMvc.perform(get("/apps/inventory/redirect").session(session)).andExpect(status().isFound())
                .andExpect(header().string("Location", "/apps/inventory/orders?id=2"));
        mockMvc.perform(get("/apps/inventory/outside").session(session)).andExpect(status().isBadGateway());
        mockMvc.perform(post("/apps/inventory/confirm").session(session).header("Origin", "https://untrusted.example"))
                .andExpect(status().isForbidden());
        assertThat(inventoryUpgradeProbes.get()).isEqualTo(1);
        assertThat(inventoryWrites.get()).isEqualTo(1);
        jdbc.update("update summer_tenant_member set status='INACTIVE' where tenant_id=? and subject='summer-user'", "app-enterprise");
        try {
            mockMvc.perform(get(url).session(session)).andExpect(status().isForbidden());
        } finally {
            jdbc.update("update summer_tenant_member set status='ACTIVE' where tenant_id=? and subject='summer-user'", "app-enterprise");
        }

        var edit = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(
                        org.springframework.http.HttpMethod.PATCH, "/api/security/applications/{id}", id)
                .param("version", "1").param("name", "Inventory").param("description", "Inventory app")
                .param("servicePath", "/apps/stock").param("serviceUrl", upstreamOrigin() + "/stock").with(manager());
        mockMvc.perform(edit).andExpect(status().isOk());
        mockMvc.perform(get("/api/security/oauth-clients").with(manager()))
                .andExpect(jsonPath("$.data.applications[0].proxyProtocol").doesNotExist());
        mockMvc.perform(get(url).session(session)).andExpect(status().isNotFound());
        mockMvc.perform(get("/apps/stock/orders").session(session)).andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string("GET /stock/orders /apps/stock"));
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/security/applications")
                        .param("accessType", "PROXY").param("name", "Other").param("description", "Other app")
                        .param("servicePath", "/apps/other").param("serviceUrl", upstreamOrigin() + "/web?query=invalid").with(manager()))
                .andExpect(status().isBadRequest());
    }

    private String applicationProfileResource() {
        return jdbc.queryForObject("""
                select resource_id from summer_interface_resource where active=true and http_method='GET'
                and normalized_path='/api/v1/enterprises/{enterpriseId}/application-profile'
                """, String.class);
    }

    @Test
    void derivesApplicationTenantAndCreatorFromLiveMembershipAndDoesNotEditOwnership() throws Exception {
        seedEnterprises();
        String path = "/api/security/applications";
        var create = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(path)
                .param("name", "Context-owned application").param("description", "Created in active tenant");
        mockMvc.perform(create.header("X-Enterprise-Id", "other-app-enterprise").with(manager()))
                .andExpect(status().isForbidden());

        var staleMembership = manager("user", "other-app-enterprise");
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(path)
                        .param("name", "Stale membership").param("description", "Must not be saved")
                        .header("X-Enterprise-Id", "other-app-enterprise").with(staleMembership))
                .andExpect(status().isForbidden());

        var withTwoTenants = manager("user", "app-enterprise", "other-app-enterprise");
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(path)
                        .param("name", "Unselected tenant").param("description", "Must select a tenant")
                        .with(withTwoTenants)).andExpect(status().isForbidden());

        assertThat(jdbc.queryForObject("select count(*) from summer_application_connection", Integer.class)).isZero();

        var domain = com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.tenant("other-app-enterprise");
        managed.activeUser(domain, "context-creator");
        var platform = com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.platform();
        managed.grant(platform, "context-creator", "security.oauth-client.write");
        var member = manager("context-creator", "app-enterprise", "other-app-enterprise");
        var created = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(path)
                        .param("name", "Owned application").param("description", "Attribution is automatic")
                        .param("enterpriseId", "app-enterprise").param("owner", "spoofed-creator")
                        .header("X-Enterprise-Id", "other-app-enterprise").with(member))
                .andExpect(status().isCreated()).andReturn();
        String id = json(created, "$.data.applicationId");
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(
                        org.springframework.http.HttpMethod.PATCH, path + "/{applicationId}", id)
                .param("name", "Renamed application").param("description", "Edited metadata")
                .param("version", "1").with(manager())).andExpect(status().isOk());
        assertThat(jdbc.queryForMap("select tenant_id,owner_name,name from summer_application_connection where application_id=?", id))
                .containsEntry("tenant_id", "other-app-enterprise").containsEntry("owner_name", "context-creator")
                .containsEntry("name", "Renamed application");
    }

    @Test
    void storesReplacedApplicationIconsAtTheConfiguredDestinationAndPreservesExistingIcons() throws Exception {
        seedEnterprises();
        var image = new java.awt.image.BufferedImage(240, 240, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", bytes);
        var icon = new org.springframework.mock.web.MockMultipartFile("icon", "app.png", "image/png", bytes.toByteArray());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/security/applications")
                        .file(icon).param("enterpriseId", "app-enterprise").param("name", "图标测试")
                        .param("description", "描述").param("owner", "负责人").with(manager()))
                .andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("select count(*) from summer_application_connection", Integer.class)).isZero();
        var profile = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/security/applications")
                        .param("enterpriseId", "app-enterprise").param("name", "图标测试")
                        .param("description", "描述").param("owner", "负责人").with(manager()))
                .andExpect(status().isCreated()).andReturn();
        String id = json(profile, "$.data.applicationId");
        // Existing installations can still have icons written before file storage was configured.
        jdbc.update("update summer_application_connection set icon_png=? where application_id=?", bytes.toByteArray(), id);
        var repository = files.register("Application Icons", com.abluepoint.summer.sample.storage.FileStoreManager.Type.LOCAL, "app-icon-test");
        files.createFolder(repository.id(), "", "图标");
        storagePolicies.saveApplicationIcon(new com.abluepoint.summer.sample.storage.FileStoragePolicies.ApplicationIconPolicy(
                repository.id(), "图标", 0));
        assertThat(jdbc.queryForObject("select icon_png from summer_application_connection where application_id=?", byte[].class, id)).isNotEmpty();
        mockMvc.perform(get("/api/security/oauth-clients").with(manager()))
                .andExpect(jsonPath("$.data.applications[0].iconUrl").value(org.hamcrest.Matchers.startsWith("data:image/png;base64,")));

        var replace = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(
                        org.springframework.http.HttpMethod.PATCH, "/api/security/applications/{applicationId}", id)
                .file(icon).param("name", "图标测试").param("description", "描述").param("owner", "负责人")
                .param("version", "1").with(manager());
        mockMvc.perform(replace).andExpect(status().isOk());
        mockMvc.perform(replace).andExpect(status().isPreconditionFailed());
        String key = jdbc.queryForObject("select icon_key from summer_application_connection where application_id=?", String.class, id);
        assertThat(key).startsWith("图标/application-icon-").endsWith(".png");
        assertThat(jdbc.queryForObject("select icon_png from summer_application_connection where application_id=?", byte[].class, id)).isNull();
        var savedIcon = storageRoot.resolve("app-icon-test").resolve(key);
        assertThat(savedIcon).exists();
        storagePolicies.saveApplicationIcon(new com.abluepoint.summer.sample.storage.FileStoragePolicies.ApplicationIconPolicy(
                repository.id(), "", 1));
        mockMvc.perform(get("/api/security/oauth-clients").with(manager()))
                .andExpect(jsonPath("$.data.applications[0].iconUrl").value("data:image/png;base64,"
                        + java.util.Base64.getEncoder().encodeToString(java.nio.file.Files.readAllBytes(savedIcon))));
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(
                        org.springframework.http.HttpMethod.PATCH, "/api/security/applications/{applicationId}", id)
                .param("name", "图标测试").param("description", "描述").param("owner", "负责人")
                .param("version", "2").param("removeIcon", "true").with(manager())).andExpect(status().isOk());
        assertThat(savedIcon).doesNotExist();
    }

    @Test
    void editsApplicationDetailsWithoutChangingItsAutomaticallyGeneratedCredentials() throws Exception {
        seedEnterprises();
        var image = new java.awt.image.BufferedImage(240, 240, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", bytes);
        var icon = new org.springframework.mock.web.MockMultipartFile("icon", "app.png", "image/png", bytes.toByteArray());
        var icons = files.register("Inventory icons", com.abluepoint.summer.sample.storage.FileStoreManager.Type.LOCAL, "inventory-icons");
        storagePolicies.saveApplicationIcon(new com.abluepoint.summer.sample.storage.FileStoragePolicies.ApplicationIconPolicy(
                icons.id(), "", 0));
        var create = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/security/applications")
                .file(icon).param("enterpriseId", "app-enterprise").param("name", "库存应用")
                .param("description", "企业内部库存查询").param("owner", "负责人")
                .param("serviceUrl", " http://inventory:8080/api/v1 ");
        mockMvc.perform(create).andExpect(status().isUnauthorized());
        var profile = mockMvc.perform(create.with(manager())).andExpect(status().isCreated()).andReturn();
        String id = json(profile, "$.data.applicationId");
        String clientId = json(profile, "$.data.clientId");
        mockMvc.perform(get("/api/security/oauth-clients").with(manager()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].clientId").value(clientId))
                .andExpect(jsonPath("$.data.applications[0].description").value("企业内部库存查询"))
                .andExpect(jsonPath("$.data.applications[0].serviceUrl").value("http://inventory:8080/api/v1"))
                .andExpect(jsonPath("$.data.applications[0].iconUrl").value(org.hamcrest.Matchers.startsWith("data:image/png;base64,")));

        var configure = post("/api/security/oauth-clients").with(manager()).contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"applicationId":"%s","clientId":"warehouse-login","accessType":"USER_LOGIN",
                     "redirectUris":["https://warehouse.example/callback"],"scopes":["openid"]}
                    """.formatted(id));
        mockMvc.perform(configure).andExpect(status().isConflict());
        var edit = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(
                        org.springframework.http.HttpMethod.PATCH, "/api/security/applications/{applicationId}", id)
                .param("name", "库存应用更新").param("description", "更新资料").param("owner", "负责人")
                .param("version", "1").param("removeIcon", "true").with(manager());
        mockMvc.perform(edit).andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(2));
        mockMvc.perform(edit).andExpect(status().isPreconditionFailed());
        mockMvc.perform(get("/api/security/oauth-clients").with(manager())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].applicationId").value(id))
                .andExpect(jsonPath("$.data.applications[0].name").value("库存应用更新"))
                .andExpect(jsonPath("$.data.applications[0].serviceUrl").value("http://inventory:8080/api/v1"))
                .andExpect(jsonPath("$.data.applications[0].iconUrl").doesNotExist());
        var clearAddress = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(
                        org.springframework.http.HttpMethod.PATCH, "/api/security/applications/{applicationId}", id)
                .param("name", "库存应用更新").param("description", "更新资料")
                .param("version", "2").param("serviceUrl", "").with(manager());
        mockMvc.perform(clearAddress).andExpect(status().isOk());
        mockMvc.perform(get("/api/security/oauth-clients").with(manager())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.applications[0].serviceUrl").doesNotExist());
        assertThat(clients.findByClientId(clientId).getClientName()).isEqualTo("库存应用");
        assertThat(clients.findByClientId(clientId).getRedirectUris()).isEmpty();
    }

    @Test
    void readsRotatesAndAppliesApplicationCredentialsSecurityAndCatalogPermissions() throws Exception {
        seedEnterprises();
        var platform = com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.platform();
        managed.grant(platform, "credential-reader", "security.oauth-client.read");
        String group = "managed-application-test";
        jdbc.update("insert into summer_permission_group values(?,?,'application-api','业务权限子组',0,1)", platform.key(), group);
        jdbc.update("insert into summer_permission_identity values(?,?,?,'BUSINESS')", platform.key(), group, group);
        jdbc.update("insert into summer_permission values (?,?,?,'读取业务应用资料',null,'BUSINESS','AUTHORIZED',?,'ACTIVE',1)",
                platform.key(), group, group, group);
        jdbc.update("insert into summer_permission_resource values(?,?,'INTERFACE',?)", platform.key(), group, applicationProfileResource());

        var created = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/security/applications")
                        .param("name", "Managed application").param("description", "Credentials and settings").with(manager()))
                .andExpect(status().isCreated()).andReturn();
        String appId = json(created, "$.data.applicationId");
        String clientId = json(created, "$.data.clientId");
        String original = json(created, "$.data.clientSecret");
        String app = "/api/security/applications/" + appId;
        var reader = SecurityMockMvcRequestPostProcessors.jwt().jwt(t -> t.subject("credential-reader"))
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_security.oauth-client.write"));
        mockMvc.perform(post(app + "/credentials").with(reader)).andExpect(status().isForbidden());
        mockMvc.perform(post(app + "/credentials").with(manager())).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.clientSecret").value(original));
        assertThat(jdbc.queryForObject("select client_secret_ciphertext from summer_application_connection where application_id=?",
                String.class, appId)).doesNotContain(original);

        var rotated = mockMvc.perform(post(app + "/credentials/rotate").param("version", "1").with(manager()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.clientId").value(clientId)).andReturn();
        String secret = json(rotated, "$.data.clientSecret");
        assertThat(secret).isNotEqualTo(original);
        mockMvc.perform(post(app + "/credentials").with(manager())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.clientSecret").value(secret));
        serviceToken(clientId, original).andExpect(status().isUnauthorized());
        String bearer = "Bearer " + json(serviceToken(clientId, secret).andExpect(status().isOk()).andReturn(), "$.access_token");
        String profile = "/api/v1/enterprises/app-enterprise/application-profile";
        mockMvc.perform(get(profile).header("Authorization", bearer)).andExpect(status().isForbidden());

        mockMvc.perform(put(app + "/security").with(manager()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"version":2,"ipAllowlist":"127.0.0.*;2001:db8::/32","redirectUris":"https://client.example/callback",
                             "inAppLoginUrls":"https://client.example/home;http://localhost:5173/start"}
                            """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(3));
        mockMvc.perform(get(app + "/security").with(manager())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ipAllowlist[1]").value("2001:db8::/32"))
                .andExpect(jsonPath("$.data.redirectUris[0]").value("https://client.example/callback"))
                .andExpect(jsonPath("$.data.inAppLoginUrls[1]").value("http://localhost:5173/start"));
        String listingUrl = "$.data.applications[?(@.applicationId == '" + appId + "')].inAppLoginUrl";
        mockMvc.perform(get("/api/security/oauth-clients").with(manager())).andExpect(status().isOk())
                .andExpect(jsonPath(listingUrl).value(org.hamcrest.Matchers.contains("https://client.example/home")));
        assertThat(clients.findByClientId(clientId).getAuthorizationGrantTypes()).contains(AuthorizationGrantType.AUTHORIZATION_CODE);
        var authorize = UriComponentsBuilder.fromPath("/oauth2/authorize")
                .queryParam("response_type", "code").queryParam("client_id", clientId)
                .queryParam("scope", "openid profile").queryParam("state", "managed-state")
                .queryParam("code_challenge", "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
                .queryParam("code_challenge_method", "S256");
        var registered = authorize.cloneBuilder().queryParam("redirect_uri", "https://client.example/callback").build().encode().toUri();
        var navigation = mockMvc.perform(get(registered).header("Accept", "text/html"))
                .andExpect(status().is3xxRedirection()).andReturn();
        var session = (org.springframework.mock.web.MockHttpSession) navigation.getRequest().getSession(false);
        mockMvc.perform(post("/login").session(session).param("username", "summer-user")
                        .param("password", loginPassword).with(SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().is3xxRedirection());
        mockMvc.perform(get(authorize.queryParam("redirect_uri", "https://client.example/other").build().encode().toUri()).session(session))
                .andExpect(status().isBadRequest());
        var callback = mockMvc.perform(get(registered).session(session)).andExpect(status().is3xxRedirection()).andReturn();
        String code = UriComponentsBuilder.fromUriString(callback.getResponse().getRedirectedUrl()).build().getQueryParams().getFirst("code");
        mockMvc.perform(post("/oauth2/token").with(SecurityMockMvcRequestPostProcessors.httpBasic(clientId, secret))
                        .param("grant_type", "authorization_code").param("code", code)
                        .param("redirect_uri", "https://client.example/callback")
                        .param("code_verifier", "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id_token").isNotEmpty());
        mockMvc.perform(get(app + "/permissions").with(manager())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assignablePermissionIds").value(org.hamcrest.Matchers.hasItem(group)))
                .andExpect(jsonPath("$.data.choices[?(@.permissionId == '" + group + "')].type").value(org.hamcrest.Matchers.hasItem("BUSINESS")))
                .andExpect(jsonPath("$.data.groups[?(@.groupId == '" + group + "')].parentGroupId").value(org.hamcrest.Matchers.hasItem("application-api")));
        mockMvc.perform(put(app + "/permissions").with(manager()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":3,\"permissionIds\":\"arbitrary-permission\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put(app + "/permissions").with(manager()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":3,\"permissionIds\":\"" + group + "\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(get(profile).header("Authorization", bearer)).andExpect(status().isOk());
        mockMvc.perform(get(profile).header("Authorization", bearer).header("X-Forwarded-For", "127.0.0.1")
                        .with(request -> { request.setRemoteAddr("192.0.2.8"); return request; }))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(profile).header("Authorization", bearer)
                        .with(request -> { request.setRemoteAddr("2001:db8:10::8"); return request; }))
                .andExpect(status().isOk());
        jdbc.update("update summer_permission set status='DISABLED' where domain_key=? and permission_id=?", platform.key(), group);
        mockMvc.perform(get(profile).header("Authorization", bearer)).andExpect(status().isForbidden());
        mockMvc.perform(get(app + "/permissions").with(manager())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.permissionIds").value(org.hamcrest.Matchers.hasItem(group)))
                .andExpect(jsonPath("$.data.assignablePermissionIds").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem(group))))
                .andExpect(jsonPath("$.data.choices[?(@.permissionId == '" + group + "')].status").value(org.hamcrest.Matchers.hasItem("DISABLED")));
        mockMvc.perform(put(app + "/permissions").with(manager()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":4,\"permissionIds\":\"\"}")).andExpect(status().isOk());
        mockMvc.perform(put(app + "/security").with(manager()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":5,\"ipAllowlist\":\"\",\"redirectUris\":\"\",\"inAppLoginUrls\":\"\"}"))
                .andExpect(status().isOk());
        assertThat(clients.findByClientId(clientId).getAuthorizationGrantTypes()).doesNotContain(AuthorizationGrantType.AUTHORIZATION_CODE);
        mockMvc.perform(get("/api/security/oauth-clients").with(manager())).andExpect(status().isOk())
                .andExpect(jsonPath(listingUrl).value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("https://client.example/home"))));
    }

    @Test
    void generatesCredentialsForBothModernAndCompatiblePublicLoginCreation() throws Exception {
        seedEnterprises();
        String path = "/api/security/applications";
        for (String invalid : java.util.List.of("ftp://inventory/", "http:inventory", "http://inventory:70000/", "https://u:p@inventory/")) {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(path)
                            .param("name", "Inventory").param("description", "Test")
                            .param("accessType", "SERVICE").param("serviceUrl", invalid).with(manager()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.data.error.violations[0].field").value("serviceUrl"));
        }
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(path)
                        .param("name", "Login").param("description", "Test")
                        .param("accessType", "USER_LOGIN").with(manager()))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("select count(*) from oauth2_registered_client", Integer.class)).isZero();

        var service = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(path)
                        .param("name", "Inventory").param("description", "Test")
                        .param("accessType", "SERVICE").param("serviceUrl", "http://inventory:8080/api").with(manager()))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store")).andReturn();
        String serviceId = json(service, "$.data.clientId");
        String secret = json(service, "$.data.clientSecret");
        assertThat(serviceId).startsWith("app-");
        assertThat(secret).hasSize(43);
        assertThat(clients.findByClientId(serviceId).getClientSecret()).isNotEqualTo(secret);
        serviceToken(serviceId, secret).andExpect(status().isOk());
        var reset = mockMvc.perform(patch("/api/security/oauth-clients/{clientId}", serviceId).with(manager())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":1,\"rotateSecret\":true}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store")).andReturn();
        String replacement = json(reset, "$.data.clientSecret");
        assertThat(replacement).isNotEqualTo(secret);
        serviceToken(serviceId, secret).andExpect(status().isUnauthorized());
        serviceToken(serviceId, replacement).andExpect(status().isOk());

        var login = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(path)
                        .param("name", "Login").param("description", "Test").param("accessType", "USER_LOGIN")
                        .param("redirectUris", "https://login.example/callback\nhttp://localhost:8080/callback").with(manager()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.clientSecret").isNotEmpty()).andReturn();
        String loginId = json(login, "$.data.clientId");
        assertThat(loginId).startsWith("app-").isNotEqualTo(serviceId);
        var publicClient = clients.findByClientId(loginId);
        assertThat(publicClient.getClientAuthenticationMethods()).contains(ClientAuthenticationMethod.NONE, ClientAuthenticationMethod.CLIENT_SECRET_BASIC);
        assertThat(publicClient.getClientSecret()).isNotEqualTo(json(login, "$.data.clientSecret"));
        assertThat(publicClient.getClientSettings().isRequireProofKey()).isTrue();
        assertThat(publicClient.getRedirectUris()).containsExactlyInAnyOrder("https://login.example/callback", "http://localhost:8080/callback");
        mockMvc.perform(patch("/api/security/oauth-clients/{clientId}", loginId).with(manager())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":1,\"rotateSecret\":true}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/security/oauth-clients").with(manager())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[*].clientId").value(org.hamcrest.Matchers.containsInAnyOrder(serviceId, loginId)))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString()).doesNotContain(secret, replacement));
    }

    @Test
    void registersLoginConnectionAndExchangesOnlyItsRegisteredPkceCallback() throws Exception {
        seedEnterprises();
        var created = mockMvc.perform(post("/api/security/oauth-clients").with(manager()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"clientId":"external-login","clientName":"External login","accessType":"USER_LOGIN",
                             "tenantId":"app-enterprise","owner":"Integration owner",
                             "redirectUris":["https://external.example/callback"],"scopes":["openid","profile"]}
                            """))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.applicationId").isNotEmpty())
                .andExpect(jsonPath("$.data.clientSecret").doesNotExist()).andReturn();
        assertThat(clients.findByClientId("external-login").getClientSettings().isRequireProofKey()).isTrue();
        assertThat(jdbc.queryForObject("select registered_client_id from summer_application_connection where application_id=?",
                String.class, json(created, "$.data.applicationId"))).isEqualTo(clients.findByClientId("external-login").getId());

        var authorize = UriComponentsBuilder.fromPath("/oauth2/authorize")
                .queryParam("response_type", "code").queryParam("client_id", "external-login")
                .queryParam("scope", "openid profile").queryParam("state", "connection-state")
                .queryParam("code_challenge", "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
                .queryParam("code_challenge_method", "S256");
        var valid = authorize.cloneBuilder().queryParam("redirect_uri", "https://external.example/callback").build().encode().toUri();
        var navigation = mockMvc.perform(get(valid).header("Accept", "text/html"))
                .andExpect(status().is3xxRedirection()).andReturn();
        var session = (org.springframework.mock.web.MockHttpSession) navigation.getRequest().getSession(false);
        mockMvc.perform(post("/login").session(session).param("username", "summer-user")
                        .param("password", loginPassword).with(SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().is3xxRedirection());
        mockMvc.perform(get(authorize.queryParam("redirect_uri", "https://external.example/wrong").build().encode().toUri())
                        .session(session)).andExpect(status().isBadRequest());
        var callback = mockMvc.perform(get(valid).session(session)).andExpect(status().is3xxRedirection()).andReturn();
        String code = UriComponentsBuilder.fromUriString(callback.getResponse().getRedirectedUrl()).build().getQueryParams().getFirst("code");
        assertThat(code).isNotBlank();
        exchange(code, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa").andExpect(status().is4xxClientError());
        exchange(code, "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk").andExpect(status().isOk())
                .andExpect(jsonPath("$.access_token").isNotEmpty()).andExpect(jsonPath("$.id_token").isNotEmpty());

        String appId = json(created, "$.data.applicationId");
        mockMvc.perform(post("/api/security/applications/{id}/credentials", appId).with(manager()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.clientSecret").doesNotExist());
        mockMvc.perform(post("/api/security/applications/{id}/credentials/rotate", appId).param("version", "1").with(manager()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.clientId").value("external-login"))
                .andExpect(jsonPath("$.data.clientSecret").isNotEmpty());
        var nextCallback = mockMvc.perform(get(valid).session(session)).andExpect(status().is3xxRedirection()).andReturn();
        String nextCode = UriComponentsBuilder.fromUriString(nextCallback.getResponse().getRedirectedUrl()).build().getQueryParams().getFirst("code");
        exchange(nextCode, "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk").andExpect(status().isOk())
                .andExpect(jsonPath("$.id_token").isNotEmpty());
    }

    @Test
    void deletesDraftAndConfiguredApplicationsWithCurrentVersionAndDeletePermission() throws Exception {
        seedEnterprises();
        createEditableClient();
        var platform = com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.platform();
        managed.grant(platform, "application-reader", "security.oauth-client.read");
        var readerWithWriteScope = SecurityMockMvcRequestPostProcessors.jwt().jwt(t -> t.subject("application-reader"))
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_security.oauth-client.write"));
        String path = "/api/security/applications/{applicationId}";
        var draft = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/security/applications")
                        .param("enterpriseId", "app-enterprise").param("name", "Draft")
                        .param("description", "Unconfigured app").param("owner", "Owner").with(manager()))
                .andExpect(status().isCreated()).andReturn();
        String draftId = json(draft, "$.data.applicationId");
        mockMvc.perform(delete(path, draftId).param("version", "1").with(readerWithWriteScope)).andExpect(status().isForbidden());
        mockMvc.perform(delete(path, draftId).param("version", "2").with(manager())).andExpect(status().isPreconditionFailed());
        mockMvc.perform(delete(path, draftId).param("version", "1").with(manager())).andExpect(status().isOk());
        mockMvc.perform(delete(path, draftId).param("version", "1").with(manager())).andExpect(status().isNotFound());

        var configured = mockMvc.perform(post("/api/security/oauth-clients").with(manager()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"clientId":"external-service","clientName":"External service","accessType":"SERVICE",
                             "enterpriseId":"app-enterprise","owner":"Integration owner",
                             "scopes":["enterprise.application-profile.read"]}
                            """))
                .andExpect(status().isCreated()).andReturn();
        String secret = json(configured, "$.data.clientSecret");
        String bearer = "Bearer " + json(serviceToken(secret).andExpect(status().isOk()).andReturn(), "$.access_token");
        String serviceProfile = "/api/v1/enterprises/app-enterprise/application-profile";
        mockMvc.perform(get(serviceProfile).header("Authorization", bearer)).andExpect(status().isOk());

        String configuredId = json(configured, "$.data.applicationId");
        mockMvc.perform(delete(path, configuredId).param("version", "1").with(manager())).andExpect(status().isOk());
        serviceToken(secret).andExpect(status().isUnauthorized());
        mockMvc.perform(get(serviceProfile).header("Authorization", bearer)).andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/security/oauth-clients/external-service").with(manager())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":1,\"status\":\"ACTIVE\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/security/oauth-clients").with(manager())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.applications").isEmpty())
                .andExpect(jsonPath("$.data.items[*].clientId").value(org.hamcrest.Matchers.contains("editable-client")));
        assertThat(jdbc.queryForObject("select count(*) from summer_application_connection where deleted_at is not null", Integer.class)).isEqualTo(2);
    }

    @Test
    void serviceCredentialsAreScopedRotatableAndIndependentlyDisabled() throws Exception {
        seedEnterprises();
        createEditableClient();
        var request = post("/api/security/oauth-clients").with(manager()).contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"clientId":"external-service","clientName":"External service","accessType":"SERVICE",
                     "enterpriseId":"app-enterprise","owner":"Integration owner",
                     "scopes":["enterprise.application-profile.read"]}
                    """);
        var created = mockMvc.perform(request).andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store")).andReturn();
        String secret = json(created, "$.data.clientSecret");
        assertThat(secret).hasSize(43);
        assertThat(clients.findByClientId("external-service").getClientSecret()).isNotEqualTo(secret);
        mockMvc.perform(request).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("select count(*) from summer_application_connection", Integer.class)).isEqualTo(1);

        var response = serviceToken(secret).andExpect(status().isOk()).andReturn();
        String bearer = "Bearer " + json(response, "$.access_token");
        mockMvc.perform(get("/api/v1/enterprises/app-enterprise/application-profile").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.enterpriseId").value("app-enterprise"))
                .andExpect(jsonPath("$.data.tenantId").value("app-enterprise"));
        jdbc.update("update summer_permission set status='DISABLED' where domain_key='PLATFORM:platform' and permission_id='application-api-profile'");
        try {
            mockMvc.perform(get("/api/v1/enterprises/app-enterprise/application-profile").header("Authorization", bearer))
                    .andExpect(status().isForbidden());
        } finally {
            jdbc.update("update summer_permission set status='ACTIVE' where domain_key='PLATFORM:platform' and permission_id='application-api-profile'");
        }
        mockMvc.perform(get("/api/v1/enterprises/other-app-enterprise/application-profile").header("Authorization", bearer))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/security/oauth-clients").header("Authorization", bearer)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/security/oauth-clients").with(manager())).andExpect(status().isOk())
                .andExpect(result -> assertThat(result.getResponse().getContentAsString().contains(secret)).isFalse());
        var rotation = mockMvc.perform(patch("/api/security/oauth-clients/external-service").with(manager())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":1,\"rotateSecret\":true}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store")).andReturn();
        String replacement = json(rotation, "$.data.clientSecret");
        serviceToken(secret).andExpect(status().isUnauthorized());
        serviceToken(replacement).andExpect(status().isOk());
        mockMvc.perform(patch("/api/security/oauth-clients/external-service").with(manager())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":1,\"status\":\"DISABLED\"}"))
                .andExpect(status().isPreconditionFailed());
        mockMvc.perform(patch("/api/security/oauth-clients/external-service").with(manager())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":2,\"status\":\"DISABLED\"}"))
                .andExpect(status().isOk());
        serviceToken(replacement).andExpect(status().isUnauthorized());
        assertThat(clients.findByClientId("editable-client")).isNotNull();
    }

    @Test
    void linksLegacyRegistrationWithoutReplacingItAndProtectsTheBuiltInClient() throws Exception {
        seedEnterprises();
        createEditableClient();
        RegisteredClient original = clients.findByClientId("editable-client");
        clients.save(RegisteredClient.from(original).id("installed-console").clientId("summer-ui").build());
        var consent = OAuth2AuthorizationConsent.withId(original.getId(), "owner").scope("openid").build();
        consents.save(consent);
        mockMvc.perform(patch("/api/security/oauth-clients/editable-client").with(manager())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                            {"version":1,"enterpriseId":"app-enterprise","owner":"Integration owner"}
                            """))
                .andExpect(status().isOk());
        var linked = clients.findByClientId("editable-client");
        assertThat(linked.getId()).isEqualTo(original.getId());
        assertThat(linked.getRedirectUris()).isEqualTo(original.getRedirectUris());
        assertThat(linked.getScopes()).isEqualTo(original.getScopes());
        assertThat(consents.findById(original.getId(), "owner")).isEqualTo(consent);
        mockMvc.perform(patch("/api/security/oauth-clients/summer-ui").with(manager())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":1,\"status\":\"DISABLED\"}"))
                .andExpect(status().isForbidden());
        assertThat(clients.findByClientId("summer-ui").getId()).isEqualTo("installed-console");
    }

    @Test
    void rollsBackRegistrationWhenTheApplicationCannotBePersisted() throws Exception {
        seedEnterprises();
        createEditableClient();
        var store = (JdbcSummerOAuthClientStore) clients;
        var client = RegisteredClient.from(clients.findByClientId("editable-client"))
                .id(UUID.randomUUID().toString()).clientId("rolled-back-client").build();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> store.registerApplication(client,
                new JdbcSummerOAuthClientStore.ApplicationDetails("app-enterprise", "Integration owner", "INVALID")))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(store.isRegistered(client.getClientId())).isFalse();
    }

    private void seedEnterprises() {
        for (String id : java.util.List.of("app-enterprise", "other-app-enterprise")) {
            if (jdbc.queryForObject("select count(*) from summer_enterprise where enterprise_id=?", Integer.class, id) == 0)
                jdbc.update("""
                    insert into summer_enterprise(enterprise_id,name,code,status,review_status,version,created_at,updated_at)
                    values(?,?,?,'ACTIVE','APPROVED',1,current_timestamp,current_timestamp)
                    """, id, id, id);
                com.abluepoint.summer.sample.authorization.TenantFixture.register(jdbc, id);
        }
        managed.activeUser(com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.tenant("app-enterprise"), "user");
    }

    private org.springframework.test.web.servlet.ResultActions exchange(String code, String verifier) throws Exception {
        return mockMvc.perform(post("/oauth2/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("grant_type", "authorization_code").param("client_id", "external-login")
                .param("code", code).param("redirect_uri", "https://external.example/callback").param("code_verifier", verifier));
    }

    private org.springframework.test.web.servlet.ResultActions serviceToken(String secret) throws Exception {
        return serviceToken("external-service", secret);
    }

    private org.springframework.test.web.servlet.ResultActions serviceToken(String clientId, String secret) throws Exception {
        return mockMvc.perform(post("/oauth2/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .with(SecurityMockMvcRequestPostProcessors.httpBasic(clientId, secret))
                .param("grant_type", "client_credentials").param("scope", ApplicationConnectionAccess.SERVICE_SCOPE));
    }

    private static String json(org.springframework.test.web.servlet.MvcResult result, String path) throws Exception {
        return com.jayway.jsonpath.JsonPath.read(result.getResponse().getContentAsString(), path);
    }

    @Test
    void businessFailuresKeepTheirAuditWhileUsingTheUnifiedBoundary() throws Exception {
        createEditableClient();
        mockMvc.perform(post("/api/security/oauth-clients").with(manager()).contentType("application/json")
                        .header("X-Request-Id", "oauth-duplicate")
                        .content("{\"clientId\":\"editable-client\",\"clientName\":\"Duplicate\",\"publicClient\":true,\"redirectUris\":[\"https://example.test/other\"],\"scopes\":[\"openid\"]}"))
                .andExpect(status().isConflict())
                .andExpect(UnifiedBusinessFailure.unified(30601, "Client ID already exists"));
        mockMvc.perform(patch("/api/security/oauth-clients/missing").with(manager()).contentType("application/json")
                        .header("X-Request-Id", "oauth-missing").content("{\"version\":1,\"status\":\"DISABLED\"}"))
                .andExpect(status().isNotFound())
                .andExpect(UnifiedBusinessFailure.unified(30602, "Client was not found"));
        mockMvc.perform(patch("/api/security/oauth-clients/editable-client").with(manager()).contentType("application/json")
                        .header("X-Request-Id", "oauth-stale").content("{\"version\":2,\"status\":\"DISABLED\"}"))
                .andExpect(status().isPreconditionFailed())
                .andExpect(UnifiedBusinessFailure.unified(30105, "Client version has changed; reload before retrying"));
        mockMvc.perform(patch("/api/security/oauth-clients/editable-client").with(manager()).contentType("application/json")
                        .header("X-Request-Id", "oauth-invalid").content("{\"version\":0,\"status\":\"DISABLED\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(UnifiedBusinessFailure.unified(10603, "version is required"))
                .andExpect(result -> assertThat(result.getResolvedException().getCause()).isInstanceOf(IllegalArgumentException.class));
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(
                        "/api/security/oauth-consents/missing/alice").with(manager()).header("X-Request-Id", "consent-missing"))
                .andExpect(status().isNotFound())
                .andExpect(UnifiedBusinessFailure.unified(30607, "Authorization consent was not found"));
        org.mockito.Mockito.verify(audit).record(org.mockito.ArgumentMatchers.eq("oauth_management_failed"),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(java.util.Map.of("code", "SUMMER_OAUTH_CLIENT_EXISTS", "requestId", "oauth-duplicate")));
        org.mockito.Mockito.verify(audit).record(org.mockito.ArgumentMatchers.eq("oauth_management_failed"),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(java.util.Map.of("code", "SUMMER_OAUTH_CLIENT_NOT_FOUND", "requestId", "oauth-missing")));
        org.mockito.Mockito.verify(audit).record(org.mockito.ArgumentMatchers.eq("oauth_management_failed"),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(java.util.Map.of("code", "SUMMER_OAUTH_CLIENT_VERSION_CONFLICT", "requestId", "oauth-stale")));
        org.mockito.Mockito.verify(audit).record(org.mockito.ArgumentMatchers.eq("oauth_management_failed"),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(java.util.Map.of("code", "SUMMER_OAUTH_CLIENT_INVALID", "requestId", "oauth-invalid")));
        org.mockito.Mockito.verify(audit).record(org.mockito.ArgumentMatchers.eq("oauth_management_failed"),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(java.util.Map.of("code", "SUMMER_OAUTH_CONSENT_NOT_FOUND", "requestId", "consent-missing")));
        mockMvc.perform(get("/api/security/oauth-clients").with(manager()))
                .andExpect(jsonPath("$.data.items[0].clientName").value("Before"))
                .andExpect(jsonPath("$.data.items[0].version").value(1));
    }

    @Test
    void usesPersistentStoresAndProtectsClientManagement() throws Exception {
        assertThat(clients).isNotNull();
        assertThat(authorizations).isNotNull();
        assertThat(consents).isNotNull();
        assertThat(clients.getClass().getName()).contains("Jdbc");
        assertThat(authorizations.getClass().getName()).contains("Jdbc");
        assertThat(consents.getClass().getName()).contains("Jdbc");

        mockMvc.perform(get("/api/security/oauth-clients")
                        .with(SecurityMockMvcRequestPostProcessors.jwt()))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/security/oauth-clients")
                        .with(SecurityMockMvcRequestPostProcessors.jwt().jwt(t -> t.subject("user").claim("scope", "security.oauth-client.read")).authorities(
                                new org.springframework.security.core.authority.SimpleGrantedAuthority(
                                        "SCOPE_security.oauth-client.read"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(10000));
    }

    @Test
    void clientAndConsentCanBeWrittenAndReadThroughJdbcContracts() {
        RegisteredClient client = RegisteredClient.withId(UUID.randomUUID().toString())
                .clientId("persisted-client")
                .clientName("Persisted client")
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("https://example.test/callback")
                .scope("openid")
                .build();
        clients.save(client);
        assertThat(clients.findByClientId("persisted-client").getClientName()).isEqualTo("Persisted client");

        OAuth2AuthorizationConsent consent = OAuth2AuthorizationConsent.withId(client.getId(), "admin")
                .authority(new org.springframework.security.core.authority.SimpleGrantedAuthority("openid"))
                .build();
        consents.save(consent);
        assertThat(consents.findById(client.getId(), "admin").getAuthorities())
                .extracting(Object::toString).contains("openid");
    }

    @Test
    void managesPublicClientLifecycleWithoutReturningSecrets() throws Exception {
        var admin = SecurityMockMvcRequestPostProcessors.jwt().jwt(t -> t.subject("user").claim("scope", "security.oauth-client.read security.oauth-client.write")).authorities(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_security.oauth-client.write"),
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_security.oauth-client.read"));
        mockMvc.perform(post("/api/security/oauth-clients").with(admin)
                        .contentType("application/json")
                        .content("{\"clientId\":\"managed-client\",\"clientName\":\"Managed client\",\"publicClient\":true,\"redirectUris\":[\"https://example.test/callback\"],\"scopes\":[\"openid\"]}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("X-Request-Id", org.hamcrest.Matchers.notNullValue()))
                .andExpect(jsonPath("$.data.clientId").value("managed-client"))
                .andExpect(jsonPath("$.data.clientSecret").doesNotExist());
        mockMvc.perform(patch("/api/security/oauth-clients/managed-client").with(admin)
                        .contentType("application/json").content("{\"status\":\"DISABLED\",\"version\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DISABLED"));
    }
    @Test
    void editsClientMetadataWithVersionAndPreservesPublicPkceProtocol() throws Exception {
        var admin = SecurityMockMvcRequestPostProcessors.jwt().jwt(t -> t.subject("user").claim("scope", "security.oauth-client.read security.oauth-client.write")).authorities(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_security.oauth-client.write"),
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_security.oauth-client.read"));
        mockMvc.perform(post("/api/security/oauth-clients").with(admin).contentType("application/json")
                        .content("{\"clientId\":\"editable-client\",\"clientName\":\"Before\",\"publicClient\":true,\"redirectUris\":[\"https://example.test/callback\"],\"scopes\":[\"openid\"]}"))
                .andExpect(status().isCreated());
        mockMvc.perform(patch("/api/security/oauth-clients/editable-client").with(admin).contentType("application/json")
                        .content("{\"clientName\":\"After\",\"redirectUris\":[\"https://example.test/new-callback\"],\"scopes\":[\"openid\",\"profile\"],\"version\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(2))
                .andExpect(header().exists("X-Request-Id"));
        mockMvc.perform(get("/api/security/oauth-clients").with(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].clientName").value("After"))
                .andExpect(jsonPath("$.data.items[0].redirectUris[0]").value("https://example.test/new-callback"))
                .andExpect(jsonPath("$.data.items[0].scopes").value(org.hamcrest.Matchers.containsInAnyOrder("openid", "profile")))
                .andExpect(jsonPath("$.data.items[0].version").value(2))
                .andExpect(jsonPath("$.data.items[0].authenticationMethods[0]").value("none"))
                .andExpect(jsonPath("$.data.items[0].grantTypes[0]").value("authorization_code"))
                .andExpect(jsonPath("$.data.items[0].clientSecret").doesNotExist());
        assertThat(clients.findByClientId("editable-client").getClientSettings().isRequireProofKey()).isTrue();
        assertThat(clients.findByClientId("editable-client").getClientSettings().isRequireAuthorizationConsent()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"clientName\":\"   \"",
            "\"redirectUris\":[]",
            "\"redirectUris\":[\"javascript:alert(1)\"]",
            "\"redirectUris\":[\"http://example.test/callback\"]",
            "\"redirectUris\":[\"https://example.test/callback#fragment\"]",
            "\"redirectUris\":[\"https://*.example.test/callback\"]",
            "\"redirectUris\":[\"https://example.test/callback,https://other.test/callback\"]",
            "\"redirectUris\":[null]",
            "\"scopes\":[]",
            "\"scopes\":[\"openid profile\"]",
            "\"scopes\":[\"openid,profile\"]"
    })
    void rejectsInvalidMetadataWithoutChangingVersion(String fields) throws Exception {
        createEditableClient();
        mockMvc.perform(patch("/api/security/oauth-clients/editable-client").with(manager()).contentType("application/json")
                        .content("{" + fields + ",\"version\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10603))
                .andExpect(jsonPath("$.requestId").isNotEmpty());
        mockMvc.perform(get("/api/security/oauth-clients").with(manager()))
                .andExpect(jsonPath("$.data.items[0].clientName").value("Before"))
                .andExpect(jsonPath("$.data.items[0].version").value(1));
    }

    @Test
    void staleMetadataOrStatusCannotOverwriteTheCurrentClient() throws Exception {
        createEditableClient();
        mockMvc.perform(patch("/api/security/oauth-clients/editable-client").with(manager()).contentType("application/json")
                        .content("{\"clientName\":\"Current\",\"version\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(2));
        for (String fields : new String[]{"\"clientName\":\"Stale\"", "\"status\":\"DISABLED\""}) {
            mockMvc.perform(patch("/api/security/oauth-clients/editable-client").with(manager()).contentType("application/json")
                            .content("{" + fields + ",\"version\":1}"))
                    .andExpect(status().isPreconditionFailed())
                    .andExpect(jsonPath("$.code").value(30105))
                    .andExpect(header().exists("X-Request-Id"));
        }
        mockMvc.perform(get("/api/security/oauth-clients").with(manager()))
                .andExpect(jsonPath("$.data.items[0].clientName").value("Current"))
                .andExpect(jsonPath("$.data.items[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.items[0].version").value(2));
    }

    @Test
    void metadataWritesRequirePermissionAndVersionAndKnownClient() throws Exception {
        createEditableClient();
        mockMvc.perform(patch("/api/security/oauth-clients/editable-client")
                        .with(SecurityMockMvcRequestPostProcessors.jwt().jwt(t -> t.subject("user").claim("scope", "security.oauth-client.read")).authorities(
                                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_security.oauth-client.read")))
                        .contentType("application/json").content("{\"clientName\":\"Denied\",\"version\":1}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/security/oauth-clients/editable-client").with(manager())
                        .contentType("application/json").content("{\"clientName\":\"No version\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch("/api/security/oauth-clients/missing").with(manager())
                        .contentType("application/json").content("{\"clientName\":\"Missing\",\"version\":1}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/security/oauth-clients").with(manager()))
                .andExpect(jsonPath("$.data.items[0].clientName").value("Before"))
                .andExpect(jsonPath("$.data.items[0].version").value(1));
    }

    @Test
    void twoConcurrentWritersShareOneMetadataAndStatusVersion() throws Exception {
        createEditableClient();
        var gate = new java.util.concurrent.CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var futures = java.util.stream.IntStream.range(0, 2).mapToObj(index -> executor.submit(() -> {
                gate.await();
                return mockMvc.perform(patch("/api/security/oauth-clients/editable-client").with(manager())
                                .contentType("application/json").content("{\"clientName\":\"Writer " + index + "\",\"version\":1}"))
                        .andReturn().getResponse().getStatus();
            })).toList();
            gate.countDown();
            assertThat(java.util.List.of(futures.get(0).get(), futures.get(1).get()))
                    .containsExactlyInAnyOrder(200, 412);
        }
        mockMvc.perform(get("/api/security/oauth-clients").with(manager()))
                .andExpect(jsonPath("$.data.items[0].version").value(2));
    }

    @Test
    void configuredClientSeedingPreservesDisabledMetadataAcrossRestart() throws Exception {
        createEditableClient();
        mockMvc.perform(patch("/api/security/oauth-clients/editable-client").with(manager())
                        .contentType("application/json").content("{\"clientName\":\"Persisted disabled client\",\"status\":\"DISABLED\",\"version\":1}"))
                .andExpect(status().isOk());
        var properties = new com.abluepoint.summer.security.autoconfigure.SummerSecurityProperties();
        var configured = new com.abluepoint.summer.security.autoconfigure.SummerSecurityProperties.Client();
        configured.setId("editable-client"); configured.setPublicClient(true);
        configured.setGrantTypes(java.util.List.of("authorization_code"));
        configured.setRedirectUris(java.util.List.of("https://example.test/callback"));
        properties.getAuthorizationServer().setClients(java.util.List.of(configured));
        new JdbcOAuthStorageConfiguration().seedConfiguredClients(properties, (JdbcSummerOAuthClientStore) clients,
                        org.springframework.security.crypto.factory.PasswordEncoderFactories.createDelegatingPasswordEncoder())
                .run(new org.springframework.boot.DefaultApplicationArguments());
        mockMvc.perform(get("/api/security/oauth-clients").with(manager()))
                .andExpect(jsonPath("$.data.items[0].clientName").value("Persisted disabled client"))
                .andExpect(jsonPath("$.data.items[0].status").value("DISABLED"))
                .andExpect(jsonPath("$.data.items[0].version").value(2));
        assertThat(clients.findByClientId("editable-client")).isNull();
    }

    @Test
    void duplicateClientRegistrationIsAConflictAndDoesNotReplaceMetadata() throws Exception {
        createEditableClient();
        mockMvc.perform(post("/api/security/oauth-clients").with(manager()).contentType("application/json")
                        .content("{\"clientId\":\"editable-client\",\"clientName\":\"Duplicate\",\"publicClient\":true,\"redirectUris\":[\"https://example.test/other\"],\"scopes\":[\"openid\"]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(30601));
        mockMvc.perform(get("/api/security/oauth-clients").with(manager()))
                .andExpect(jsonPath("$.data.items[0].clientName").value("Before"))
                .andExpect(jsonPath("$.data.items[0].version").value(1));
    }

    private SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor manager() {
        return manager("user", "app-enterprise");
    }

    private SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor manager(String subject, String... tenants) {
        return SecurityMockMvcRequestPostProcessors.jwt().jwt(t -> t.subject(subject)
                .claim("scope", "security.oauth-client.read security.oauth-client.write")
                .claim("enterprise_memberships", java.util.Arrays.stream(tenants)
                        .map(id -> java.util.Map.of("enterpriseId", id, "status", "ACTIVE")).toList())).authorities(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_security.oauth-client.write"),
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_security.oauth-client.read"));
    }

    private void createEditableClient() throws Exception {
        mockMvc.perform(post("/api/security/oauth-clients").with(manager()).contentType("application/json")
                        .content("{\"clientId\":\"editable-client\",\"clientName\":\"Before\",\"publicClient\":true,\"redirectUris\":[\"https://example.test/callback\"],\"scopes\":[\"openid\"]}"))
                .andExpect(status().isCreated());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false,true})
    void desktopCodeRequiresPkceAndRefreshRotationDetectsReplay(boolean setup) throws Exception {
        if (jdbc.queryForObject("select count(*) from information_schema.tables where lower(table_name)='summer_rathole_client'", Integer.class) == 0) {
            var scripts = new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator();
            for (String script : java.util.List.of("V224__rathole_connections", "V225__rathole_configuration_push",
                    "V226__separate_rathole_configuration", "V239__rathole_cross_instance_pairing",
                    "V240__separate_rathole_pairing_and_forwarding"))
                scripts.addScript(new ClassPathResource("db/fixtures/mysql/" + script + ".sql"));
            scripts.addScript(new ClassPathResource("db/migration/mysql/V1_0_15__rathole_forward_remark.sql"));
            scripts.execute(jdbc.getDataSource());
        }
        var tenant = com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.tenant("ent-acme");
        managed.activeUser(tenant, "summer-user");
        managed.grantHandlers(tenant, "summer-user", (handler, path, method) -> path.startsWith("/api/v1/enterprises/{enterpriseId}/runtime-connections"));
        String scopes = "enterprise.agent-execution.run platform.capabilities.read platform.capabilities.write"
                + (setup ? " summer.connections.setup enterprise.agent-runtimes.write" : "");
        var register = new DesktopOAuth().registerDesktop((JdbcSummerOAuthClientStore) clients);
        register.run(null);
        register.run(null);
        assertThat(clients.findByClientId(DesktopOAuth.CLIENT_ID).getClientSecret()).isNull();
        mockMvc.perform(patch("/api/security/oauth-clients/summer-desktop").with(manager())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":1,\"status\":\"DISABLED\"}"))
                .andExpect(status().isForbidden());
        var platform = com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.platform();
        managed.grantHandlers(platform, "summer-user", (handler, path, method) -> path.startsWith("/api/v1/platform/files/") || path.startsWith("/api/v1/platform/rathole-connections/"));
        String callback = "http://127.0.0.1:43819/oauth2/callback";
        var url = UriComponentsBuilder.fromPath("/oauth2/authorize").queryParam("client_id", DesktopOAuth.CLIENT_ID)
                .queryParam("response_type", "code").queryParam("scope", scopes)
                .queryParam("state", "desktop-state").queryParam("summer_remember_login", "true");
        var session = new org.springframework.mock.web.MockHttpSession();
        mockMvc.perform(post("/login").session(session).param("username","summer-user")
                        .param("password",loginPassword).with(SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().is3xxRedirection());
        var invalid = url.cloneBuilder().queryParam("redirect_uri","http://127.0.0.1:43819/other").build().encode().toUri();
        mockMvc.perform(get(invalid).session(session)).andExpect(status().isBadRequest());
        var redirect = url.queryParam("redirect_uri",callback);
        var missing = mockMvc.perform(get(redirect.build().encode().toUri()).session(session)).andReturn().getResponse();
        assertThat(missing.getStatus() == 400 || (missing.getRedirectedUrl() != null
                && missing.getRedirectedUrl().contains("error="))).isTrue();
        var authorize = redirect.queryParam("code_challenge", "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
                .queryParam("code_challenge_method","S256").build().encode().toUri();
        var review = mockMvc.perform(get(authorize).session(session)).andExpect(status().isOk()).andReturn();
        String html = review.getResponse().getContentAsString();
        var matcher = java.util.regex.Pattern.compile("name=\"state\"[^>]*value=\"([^\"]+)\"").matcher(html);
        assertThat(matcher.find()).isTrue();
        var allowed = mockMvc.perform(post("/oauth2/authorize").session(session).with(SecurityMockMvcRequestPostProcessors.csrf())
                .param("state",matcher.group(1)).param("client_id",DesktopOAuth.CLIENT_ID)
                .param("scope", scopes.split(" "))).andExpect(status().is3xxRedirection()).andReturn();
        var code = UriComponentsBuilder.fromUriString(allowed.getResponse().getRedirectedUrl()).build().getQueryParams().getFirst("code");
        assertThat(code).isNotBlank();
        var first = redeemDesktop(callback, code);
        String refresh = json(first, "$.refresh_token");
        var deadline = authorizations.findById(refresh.substring(0, refresh.indexOf('.'))).getRefreshToken().getToken().getExpiresAt();
        var second = mockMvc.perform(post("/oauth2/token").param("client_id",DesktopOAuth.CLIENT_ID)
                        .param("grant_type","refresh_token").param("refresh_token",refresh))
                .andExpect(status().isOk()).andReturn();
        String rotated = json(second, "$.refresh_token");
        var stored = authorizations.findById(rotated.substring(0, rotated.indexOf('.')));
        assertThat(DesktopOAuth.remembersLogin(stored)).isTrue();
        assertThat(stored.getRefreshToken().getToken().getExpiresAt()).isEqualTo(deadline);
        mockMvc.perform(post("/oauth2/token").param("client_id",DesktopOAuth.CLIENT_ID)
                        .param("grant_type","refresh_token").param("refresh_token",rotated)
                        .param("scope","security.oauth-client.write"))
                .andExpect(status().isBadRequest());
        assertThat(!rotated.equals(refresh)).isTrue();
        var repository = files.register("Desktop OAuth " + setup, com.abluepoint.summer.sample.storage.FileStoreManager.Type.LOCAL,
                "desktop-oauth-" + UUID.randomUUID());
        String filesPath = "/api/v1/platform/files/" + repository.id();
        String bearer = "Bearer " + json(second, "$.access_token");
        String network = "/api/v1/platform/rathole-connections";
        String runtimes = "/api/v1/enterprises/ent-acme/runtime-connections";
        mockMvc.perform(get(network + "/clients").header("Authorization", bearer))
                .andExpect(setup ? status().isOk() : status().isForbidden());
        mockMvc.perform(get(network + "/clients/server-options").header("Authorization", bearer))
                .andExpect(setup ? status().isOk() : status().isForbidden());
        mockMvc.perform(post(network + "/servers/reviews/" + UUID.randomUUID()).header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":1,\"decision\":\"APPROVE\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(network + "/servers").header("Authorization", bearer)).andExpect(status().isForbidden());
        mockMvc.perform(get(network + "/servers/forwards").header("Authorization", bearer)).andExpect(status().isForbidden());
        mockMvc.perform(post(runtimes + "/" + UUID.randomUUID() + ":rotate").header("Authorization", bearer))
                .andExpect(status().isForbidden());
        org.mockito.Mockito.doReturn(java.util.List.of("ok")).when(redis).execute(
                org.mockito.ArgumentMatchers.any(org.springframework.data.redis.core.script.RedisScript.class),
                org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.any(Object[].class));
        mockMvc.perform(post(runtimes).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                .content("""
                   {"name":"desktop-auto","provider":"CODEX_APP_SERVER","localDirectory":"/tmp/desktop-demo","appServerAddress":"tcp://127.0.0.1:18501"}
                   """)).andExpect(setup ? status().isCreated() : status().isForbidden());
        String password = UUID.randomUUID().toString();
        var client = mockMvc.perform(post(network + "/clients/management").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"test-client\",\"managementUrl\":\"http://127.0.0.1:18503\",\"password\":\"" + password + "\"}"))
                .andExpect(setup ? status().isOk() : status().isForbidden()).andReturn();
        if (setup) {
            mockMvc.perform(post(network + "/clients/" + json(client,"$.data.id") + "/management/password")
                            .header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.password").value(password));
        }
        // A fresh access token must work without a browser cookie. An older token must no longer work.
        mockMvc.perform(get(filesPath + "/entries").header("Authorization", "Bearer " + json(first, "$.access_token")))
                .andExpect(status().isUnauthorized());
        byte[] bytes = "desktop sync after refresh".getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(filesPath + "/upload")
                .file("file", bytes).header("Authorization", bearer)).andExpect(status().isBadRequest());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(filesPath + "/upload")
                .file(new org.springframework.mock.web.MockMultipartFile("file","demo.txt","text/plain",bytes))
                .header("Authorization", bearer)).andExpect(status().isOk());
        mockMvc.perform(get(filesPath + "/download").param("key","demo.txt").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().bytes(bytes));
        mockMvc.perform(delete(filesPath + "/entries").param("key","demo.txt").header("Authorization", bearer))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/oauth2/token").param("client_id",DesktopOAuth.CLIENT_ID)
                        .param("grant_type","refresh_token").param("refresh_token",refresh))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_grant"));
        mockMvc.perform(post("/oauth2/token").param("client_id",DesktopOAuth.CLIENT_ID)
                        .param("grant_type","refresh_token").param("refresh_token",rotated))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get(filesPath + "/entries").header("Authorization",bearer)).andExpect(status().isUnauthorized());
        var next = mockMvc.perform(get(authorize).session(session)).andExpect(status().is3xxRedirection()).andReturn();
        var nextCode = UriComponentsBuilder.fromUriString(next.getResponse().getRedirectedUrl()).build().getQueryParams().getFirst("code");
        String last = json(redeemDesktop(callback,nextCode), "$.refresh_token");
        mockMvc.perform(post("/oauth2/revoke").param("client_id",DesktopOAuth.CLIENT_ID)
                .param("token",last).param("token_type_hint","refresh_token")).andExpect(status().isOk());
        mockMvc.perform(post("/oauth2/token").param("client_id",DesktopOAuth.CLIENT_ID)
                .param("grant_type","refresh_token").param("refresh_token",last)).andExpect(status().isBadRequest());
    }

    private org.springframework.test.web.servlet.MvcResult redeemDesktop(String callback, String code) throws Exception {
        return mockMvc.perform(post("/oauth2/token").param("client_id",DesktopOAuth.CLIENT_ID)
                        .param("grant_type","authorization_code").param("code",code).param("redirect_uri",callback)
                        .param("code_verifier","dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.access_token").isNotEmpty())
                .andExpect(jsonPath("$.refresh_token").isNotEmpty()).andReturn();
    }
}
