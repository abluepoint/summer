package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.sample.persistence.JpaQueries;
import java.io.IOException;
import com.abluepoint.summer.sample.authorization.AuthorizationService;
import com.abluepoint.summer.sample.authorization.api.permission.ProjectFileGrantController;
import com.abluepoint.summer.sample.authorization.application.permission.ManagedConsumerAccess;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionManagementGuard;
import com.abluepoint.summer.sample.development.ProjectFiles;
import com.abluepoint.summer.sample.development.RemoteCodexChannel;
import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import com.abluepoint.summer.sample.storage.FileStorageService;
import com.abluepoint.summer.sample.storage.FileStoreManager;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyStore;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static com.abluepoint.summer.sample.development.ProjectFiles.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Timeout(100)
@EnabledIfEnvironmentVariable(named = "SUMMER_PROJECT_FILES_SHARED_TESTS", matches = "1")
class RuntimeProjectFilesHttpTest {
    private static final String TENANT = "files-test-tenant";
    private static final String SHARED = "files-test-other-tenant";
    private static final String PASSWORD = "test-keystore-only";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String REDIS = "summer-project-files-redis-" + UUID.randomUUID();
    private static final String RUSTFS = "summer-project-files-rustfs-" + UUID.randomUUID();
    private static final String MYSQL = "summer-project-files-mysql-" + UUID.randomUUID();
    private static final String OBJECT_USER = "summer-fixture";
    private static final String OBJECT_SECRET = UUID.randomUUID().toString();
    private static final String MASTER_KEY = UUID.randomUUID().toString();
    private static final String DATABASE_PASSWORD = UUID.randomUUID().toString();
    private static int redisPort;
    private static int objectPort;
    private static int databasePort;
    @TempDir static Path containerMaterial;
    @TempDir Path temp;

    @BeforeAll
    static void startDependencies() throws Exception {
        Path key = Files.createFile(containerMaterial.resolve("rustfs.env"),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(key, "RUSTFS_ACCESS_KEY=" + OBJECT_USER + "\nRUSTFS_SECRET_KEY=" + OBJECT_SECRET + "\n");
        Path databaseEnv = Files.createFile(containerMaterial.resolve("mysql.env"),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(databaseEnv, "MYSQL_ROOT_PASSWORD=" + DATABASE_PASSWORD + "\nMYSQL_ROOT_HOST=%\n");
        shell("docker", "run", "--detach", "--rm", "--name", MYSQL, "-p", "127.0.0.1::3306",
                "--env-file", databaseEnv.toString(), "--tmpfs", "/var/lib/mysql:rw,nosuid,nodev,mode=1777",
                "mysql:8.4", "--innodb-buffer-pool-size=64M");
        databasePort = mappedPort(MYSQL, 3306);
        Files.deleteIfExists(databaseEnv);
        shell("docker", "run", "--detach", "--rm", "--name", REDIS, "-p", "127.0.0.1::6379",
                "redis:7-alpine", "redis-server", "--save", "", "--appendonly", "no");
        redisPort = mappedPort(REDIS, 6379);
        shell("docker", "run", "--detach", "--rm", "--name", RUSTFS, "-p", "127.0.0.1::9000",
                "--env-file", key.toString(), "--tmpfs", "/data:rw,nosuid,nodev,mode=1777",
                "rustfs/rustfs:1.0.6");
        objectPort = mappedPort(RUSTFS, 9000);
        Files.deleteIfExists(key);
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build()) {
            awaitStorage(client);
        }
        long startupDeadline = System.nanoTime() + Duration.ofSeconds(75).toNanos();
        String lastError = "no valid connection";
        while (System.nanoTime() - startupDeadline < 0) {
            try (var connection = DriverManager.getConnection(databaseUrl("mysql"), "root", DATABASE_PASSWORD)) {
                if (connection.isValid(1)) return;
            } catch (SQLException waiting) {
                lastError = waiting.getSQLState() + "/" + waiting.getErrorCode();
            }
            Thread.sleep(500);
        }
        throw new AssertionError("The isolated MySQL instance did not become ready (" + lastError + ")");
    }

    private static void awaitStorage(HttpClient client) throws Exception {
        for (int attempt = 0; attempt < 50; attempt++) {
            try {
                var ready = client.send(HttpRequest.newBuilder(URI.create(objectEndpoint() + "/health/ready"))
                        .timeout(Duration.ofSeconds(1)).GET().build(), HttpResponse.BodyHandlers.discarding());
                if (ready.statusCode() == 200) return;
            } catch (java.io.IOException waiting) {
                // The isolated RustFS process is still starting.
            }
            Thread.sleep(200);
        }
        throw new AssertionError("The isolated RustFS instance did not become ready");
    }

    @AfterAll
    static void stopDependencies() throws Exception {
        cleanContainer(RUSTFS);
        cleanContainer(REDIS);
        cleanContainer(MYSQL);
    }

    @Test
    void existingCheckInAuthenticatesClaimsAndRejectsCrossRuntimeAndRotatedCredentials() throws Exception {
        try (var server = startServer(); var peer = startServer(server.database(), false);
                var callers = Executors.newVirtualThreadPerTaskExecutor()) {
            var runtime = server.register(TENANT, "fixture-runtime");
            var other = server.register(TENANT, "other-fixture-runtime");
            ProjectRef ref = reference(TENANT, runtime);
            assertThat(server.post(runtime.runtime().id(), null, false, null, null).statusCode()).isEqualTo(401);
            assertThat(server.post(runtime.runtime().id(), runtime.token(), false, null, null).statusCode()).isEqualTo(204);
            var transaction = new TransactionTemplate(server.context().getBean(PlatformTransactionManager.class));
            var pending = callers.submit(() -> transaction.execute(status -> {
                try {
                    return server.files().list(ref, actor("fixture-writer"), List.of());
                } catch (java.io.IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            }));
            var claim = awaitClaim(peer, runtime);
            String id = claim.headers().firstValue(RuntimeCheckInController.FILE_REQUEST_ID).orElseThrow();
            assertThat(claim.headers().firstValue("Cache-Control")).contains("no-store");
            var envelope = JSON.readTree(claim.body());
            assertThat(envelope.path("project").asString()).isEqualTo(ref.projectId().toString());
            assertThat(envelope.path("actor").asString()).isEqualTo("fixture-writer");
            assertThat(envelope.has("root")).isFalse();
            assertThat(peer.post(other.runtime().id(), other.token(), true, id, "{\"value\":[]}").statusCode())
                    .isEqualTo(409);
            assertThat(server.post(runtime.runtime().id(), other.token(), true, id, "{\"value\":[]}").statusCode())
                    .isEqualTo(401);
            assertThat(server.post(runtime.runtime().id(), runtime.token(), true, null, null).statusCode())
                    .isEqualTo(204);
            assertThat(peer.post(runtime.runtime().id(), runtime.token(), true, id, "{\"value\":[]}").statusCode())
                    .isEqualTo(204);
            assertThat(pending.get(3, TimeUnit.SECONDS)).isEmpty();
            assertThat(server.post(runtime.runtime().id(), runtime.token(), true, id, "{\"value\":[]}").statusCode())
                    .isEqualTo(409);
            var revoked = callers.submit(() -> transaction.execute(status -> {
                try {
                    return server.files().list(ref, actor("fixture-reader"), List.of());
                } catch (java.io.IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            }));
            String revokedId = awaitClaim(peer, runtime).headers()
                    .firstValue(RuntimeCheckInController.FILE_REQUEST_ID).orElseThrow();
            server.context().getBean(JdbcTemplate.class).update(
                    "update summer_tenant_member set status='INACTIVE' where tenant_id=? and subject=?",
                    TENANT, "fixture-reader");
            assertThat(peer.post(runtime.runtime().id(), runtime.token(), true, revokedId,
                    "{\"value\":[]}").statusCode()).isEqualTo(204);
            assertThatThrownBy(() -> revoked.get(3, TimeUnit.SECONDS)).hasCauseInstanceOf(AccessDeniedException.class);
            var assignedBeforeRotation = callers.submit(() -> server.files().list(ref, actor("fixture-writer"), List.of()));
            String invalidatedId = awaitClaim(peer, runtime).headers()
                    .firstValue(RuntimeCheckInController.FILE_REQUEST_ID).orElseThrow();
            var rotated = peer.connections().rotate(TENANT, runtime.runtime().id(), actor("fixture-writer"));
            assertThatThrownBy(() -> assignedBeforeRotation.get(3, TimeUnit.SECONDS)).hasCauseInstanceOf(IOException.class);
            assertThat(server.post(runtime.runtime().id(), runtime.token(), true, invalidatedId, "{\"value\":[]}").statusCode())
                    .isEqualTo(401);
            assertThat(server.post(runtime.runtime().id(), rotated.token(), true, invalidatedId, "{\"value\":[]}").statusCode())
                    .isEqualTo(409);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SUMMER_FILE_WORKER_DOCKER_IMAGE", matches = ".+")
    void executesFileCallsInAnIsolatedLinuxFileHost() throws Exception {
        try (var server = startServer(); var peer = startServer(server.database(), false)) {
            var enrolled = server.register(TENANT, "isolated-file-runtime");
            ProjectRef ref = reference(TENANT, enrolled);
            Path config = Files.createDirectory(temp.resolve("worker-material"));
            Files.copy(server.pem(), config.resolve("ca.pem"));
            try (var resource = getClass().getResourceAsStream("/development/local_project.py")) {
                Files.copy(resource, config.resolve("local_project.py"));
            }
            Path token = Files.createFile(config.resolve("credential"),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.writeString(token, enrolled.token());
            Files.writeString(config.resolve("config.json"), JSON.writeValueAsString(Map.of(
                    "server", "https://host.docker.internal:" + peer.port(), "runtimeId", ref.runtimeId(),
                    "localDirectory", "/fixture/project",
                    "tokenFile", "/config/credential", "caFile", "/config/ca.pem", "grants", List.of(Map.of(
                            "enterprise", TENANT, "project", ref.projectId(), "root", "/fixture/project",
                            "writers", List.of("fixture-writer"), "readers", List.of("fixture-reader"))))));
            String container = "summer-project-files-" + UUID.randomUUID();
            try {
                String uid = Files.getAttribute(token, "unix:uid").toString();
                String gid = Files.getAttribute(token, "unix:gid").toString();
                shell("docker", "run", "--detach", "--rm", "--name", container, "--read-only", "--cap-drop=ALL",
                        "--security-opt=no-new-privileges", "--user", uid + ":" + gid,
                        "--tmpfs", "/fixture:rw,nosuid,nodev,mode=1777",
                        "--mount", "type=bind,source=" + config.toRealPath() + ",target=/config,readonly",
                        System.getenv("SUMMER_FILE_WORKER_DOCKER_IMAGE"), "python3", "-c", """
                        import os, sys
                        from pathlib import Path
                        root = Path('/fixture')
                        (root / 'project').mkdir()
                        (root / 'outside').mkdir()
                        (root / 'outside' / 'private.txt').write_text('outside-only')
                        (root / 'project' / 'link.txt').symlink_to(root / 'outside' / 'private.txt')
                        os.execv(sys.executable, [sys.executable, '/config/local_project.py', '--connect', '/config/config.json'])
                        """);
                awaitOnline(server, enrolled.runtime().id(), container);
                assertThat(server.connections().list(TENANT, actor("fixture-writer")))
                        .filteredOn(row -> row.id().equals(enrolled.runtime().id()))
                        .extracting(RuntimeConnectionService.View::localDirectory).containsExactly("/fixture/project");
                ProjectFiles files = server.files();
                var writer = actor("fixture-writer");
                var reader = actor("fixture-reader");
                byte[] content = "隔离文件机".getBytes(StandardCharsets.UTF_8);
                files.create(ref, writer, "Linux workspace");
                assertThat(files.addFile(ref, writer, List.of("probe.txt"), content).size()).isEqualTo(content.length);
                assertThat(files.list(ref, reader, List.of())).extracting(Entry::name).containsExactly("probe.txt");
                assertThat(files.read(ref, reader, List.of("probe.txt"), 0, 64).content()).containsExactly(content);
                assertThat(files.preview(ref, reader, List.of("probe.txt")).text()).isEqualTo("隔离文件机");
                assertThat(shell("docker", "exec", container, "cat", "/fixture/project/probe.txt")).isEqualTo("隔离文件机");
                assertThat(shell("docker", "exec", container, "uname", "-s")).isEqualTo("Linux");
                assertThat(config.resolve("probe.txt")).doesNotExist();

                assertThatThrownBy(() -> files.addFile(ref, reader, List.of("forbidden.txt"), content))
                        .isInstanceOf(AccessDeniedException.class);
                assertThatThrownBy(() -> files.list(ref, actor("fixture-outsider"), List.of()))
                        .isInstanceOf(AccessDeniedException.class);
                assertThatThrownBy(() -> files.list(ref, actor("fixture-not-a-member"), List.of()))
                        .isInstanceOf(AccessDeniedException.class);
                assertThatThrownBy(() -> files.list(new ProjectRef(SHARED, ref.runtimeId(), ref.projectId()), writer, List.of()))
                        .isInstanceOf(AccessDeniedException.class);
                assertThatThrownBy(() -> files.read(ref, reader, List.of("link.txt"), 0, 64))
                        .isInstanceOfSatisfying(IOException.class, failure -> assertThat(ReturnCode.from(failure)).isEqualTo(ReturnCode.REFUSED));
                assertThatThrownBy(() -> files.read(ref, reader, List.of("..", "outside", "private.txt"), 0, 64))
                        .isInstanceOfSatisfying(IOException.class, failure -> assertThat(ReturnCode.from(failure)).isEqualTo(ReturnCode.INVALID_REQUEST));
                assertThatThrownBy(() -> files.addFile(ref, writer, List.of("probe.txt"), new byte[]{1}))
                        .isInstanceOfSatisfying(IOException.class, failure -> assertThat(ReturnCode.from(failure)).isEqualTo(ReturnCode.CONFLICT));
                assertThat(shell("docker", "exec", container, "cat", "/fixture/project/probe.txt")).isEqualTo("隔离文件机");
                assertThat(shell("docker", "exec", container, "cat", "/fixture/outside/private.txt")).isEqualTo("outside-only");
            } finally {
                cleanContainer(container);
                Files.deleteIfExists(token);
            }
        }
    }

    @Test
    void sharesRustFsProjectsThroughFileManagerAndRejectsConcurrentOverwrite() throws Exception {
        String database = "summer-project-files-" + UUID.randomUUID();
        ProjectRef ref;
        String repositoryId;
        String bucket = "fixture-" + UUID.randomUUID();
        try (var registrar = startServer(database, true);
                var admin = software.amazon.awssdk.services.s3.S3Client.builder()
                        .endpointOverride(URI.create(objectEndpoint())).forcePathStyle(true)
                        .region(software.amazon.awssdk.regions.Region.US_EAST_1)
                        .credentialsProvider(software.amazon.awssdk.auth.credentials.StaticCredentialsProvider.create(
                                software.amazon.awssdk.auth.credentials.AwsBasicCredentials.create(OBJECT_USER, OBJECT_SECRET)))
                        .build()) {
            admin.createBucket(request -> request.bucket(bucket));
            ref = reference(TENANT, registrar.register(TENANT, "cloud-project-host"));
            var manager = registrar.context().getBean(FileStoreManager.class);
            var storage = registrar.context().getBean(FileStorageService.class);
            var localId = manager.register("本地验收仓库", FileStoreManager.Type.LOCAL, "local-fixture").id();
            var local = storage.repository(localId);
            try (var input = new java.io.ByteArrayInputStream(new byte[]{1, 2, 3})) {
                local.write("probe.bin", input, 3);
            }
            assertThat(local.readRange("probe.bin", 1, 1)).containsExactly((byte) 2);
            local.delete("probe.bin");
            assertThat(local.list("")).isEmpty();
            assertThatThrownBy(() -> local.read("probe.bin")).isInstanceOfSatisfying(
                    IOException.class, failure -> assertThat(FileStorageService.ReturnCode.from(failure)).isEqualTo(FileStorageService.ReturnCode.NOT_FOUND));
            assertThatThrownBy(() -> storage.sharedRepository(localId)).isInstanceOfSatisfying(
                    IOException.class, failure -> assertThat(FileStorageService.ReturnCode.from(failure)).isEqualTo(FileStorageService.ReturnCode.REFUSED));
            repositoryId = manager.register("项目验收仓库", FileStoreManager.Type.S3, bucket, OBJECT_USER, OBJECT_SECRET).id();
        }
        try (var first = startServer(database, false);
                var second = startServer(database, false);
                var callers = Executors.newVirtualThreadPerTaskExecutor()) {
            var writer = actor("fixture-writer");
            var reader = actor("fixture-reader");
            var managementPath = "/api/v1/platform/file-repositories/" + repositoryId + "/project-files";
            var options = second.manage(managementPath + "/options?enterpriseId=" + TENANT, null);
            assertThat(options.statusCode()).isEqualTo(200);
            assertThat(options.body()).contains(ref.runtimeId().toString(), reader.getName(), writer.getName());
            var members = List.of(new ProjectFileGrants.Member(reader.getName(), ProjectFileGrants.Access.READ),
                    new ProjectFileGrants.Member(writer.getName(), ProjectFileGrants.Access.WRITE));
            var grant = new ProjectFileGrantController.Input(TENANT, null, ref.runtimeId().toString(),
                    ref.projectId().toString(), 0, members);
            var wrongTenant = new ProjectFileGrantController.Input(SHARED, null, grant.runtimeId(),
                    grant.projectId(), 0, members);
            assertThat(first.manage(managementPath, wrongTenant).statusCode()).isEqualTo(404);
            var unknownMember = new ProjectFileGrantController.Input(TENANT, null, grant.runtimeId(), grant.projectId(),
                    0, List.of(new ProjectFileGrants.Member("missing-account", ProjectFileGrants.Access.READ)));
            assertThat(first.manage(managementPath, unknownMember).statusCode()).isEqualTo(400);
            var created = first.manage(managementPath, grant);
            assertThat(created.statusCode()).as("Grant save response: %s", created.body()).isEqualTo(200);
            var bindings = second.manage(managementPath, null);
            assertThat(bindings.statusCode()).isEqualTo(200);
            assertThat(bindings.body()).contains(ref.projectId().toString());
            first.files().create(ref, writer, "共有云项目");
            assertThat(second.files().open(ref, reader).name()).isEqualTo("共有云项目");
            byte[] data = "Cloud 6789".getBytes(StandardCharsets.UTF_8);
            List<String> path = List.of("src", "example.txt");
            first.files().addFile(ref, writer, path, data);
            assertThat(second.files().list(ref, reader, List.of("src"))).extracting(Entry::name)
                    .containsExactly("example.txt");
            var range = second.files().read(ref, reader, path, 6, 2);
            assertThat(range.content()).isEqualTo(new byte[]{'6', '7'});
            assertThat(range.more()).isTrue();
            assertThat(second.files().preview(ref, reader, path).text()).isEqualTo("Cloud 6789");

            var results = callers.invokeAll(List.of(
                    () -> addCompetingFile(first.files(), ref, writer, (byte) 1),
                    () -> addCompetingFile(second.files(), ref, writer, (byte) 2)));
            assertThat(List.of(results.get(0).get(), results.get(1).get())).containsExactlyInAnyOrder(true, false);
            byte winner = Boolean.TRUE.equals(results.getFirst().get()) ? (byte) 1 : (byte) 2;
            assertThat(second.files().read(ref, reader, List.of("src", "same.bin"), 0, 8).content()).containsExactly(winner);
            String key = "summer-project-files/" + TENANT + "/" + ref.runtimeId() + "/" + ref.projectId() + "/src/example.txt";
            var storage = second.context().getBean(FileStorageService.class).sharedRepository(repositoryId);
            try (var stored = storage.read(key)) {
                assertThat(stored.readAllBytes()).containsExactly(data);
            }
            assertThat(storage.readRange(key, 6, 2)).containsExactly((byte) '6', (byte) '7');
            assertThatThrownBy(() -> storage.read(key + ".missing"))
                    .isInstanceOfSatisfying(IOException.class, failure -> assertThat(FileStorageService.ReturnCode.from(failure)).isEqualTo(FileStorageService.ReturnCode.NOT_FOUND));
            String folder = key.substring(0, key.lastIndexOf('/'));
            try (var duplicate = new java.io.ByteArrayInputStream(new byte[]{3})) {
                assertThatThrownBy(() -> storage.upload(folder, "example.txt", duplicate, 1))
                        .isInstanceOfSatisfying(IOException.class, failure -> assertThat(FileStorageService.ReturnCode.from(failure)).isEqualTo(FileStorageService.ReturnCode.CONFLICT));
            }
            assertThatThrownBy(() -> second.files().addFile(ref, reader, List.of("denied.bin"), data))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> second.files().list(ref, actor("fixture-outsider"), List.of()))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> second.files().create(ref, writer, "重复"))
                    .isInstanceOfSatisfying(IOException.class, failure -> assertThat(ReturnCode.from(failure)).isEqualTo(ReturnCode.CONFLICT));
            assertThat(second.manage(managementPath, grant).statusCode()).isEqualTo(409);
            var revoked = Map.of("enterpriseId", TENANT, "runtimeId", ref.runtimeId().toString(),
                    "projectId", ref.projectId().toString(), "expectedVersion", 1);
            assertThat(second.manage(managementPath, revoked).statusCode()).isEqualTo(200);
            assertThatThrownBy(() -> first.files().read(ref, reader, path, 0, 8))
                    .isInstanceOf(AccessDeniedException.class);
            try (var stored = storage.read(key)) {
                assertThat(stored.readAllBytes()).containsExactly(data);
            }
        }
    }

    private static boolean addCompetingFile(ProjectFiles files, ProjectRef ref, Authentication actor, byte content)
            throws Exception {
        try {
            files.addFile(ref, actor, List.of("src", "same.bin"), new byte[]{content});
            return true;
        } catch (IOException collision) {
            assertThat(ReturnCode.from(collision)).isEqualTo(ReturnCode.CONFLICT);
            return false;
        }
    }

    private static HttpResponse<byte[]> awaitClaim(Fixture server, RuntimeConnectionService.Credential credential)
            throws Exception {
        for (int attempt = 0; attempt < 25; attempt++) {
            var reply = server.post(credential.runtime().id(), credential.token(), true, null, null);
            if (reply.statusCode() == 200) return reply;
            assertThat(reply.statusCode()).isEqualTo(204);
            Thread.sleep(100);
        }
        throw new AssertionError("The registered runtime did not receive its request");
    }

    private static void awaitOnline(Fixture server, String runtimeId, String container) throws Exception {
        for (int attempt = 0; attempt < 40; attempt++) {
            var current = server.connections().list(TENANT, actor("fixture-writer")).stream()
                    .filter(runtime -> runtime.id().equals(runtimeId)).findFirst().orElseThrow();
            if ("ONLINE".equals(current.status())) return;
            assertThat(shell("docker", "inspect", "--format", "{{.State.Running}}", container)).isEqualTo("true");
            Thread.sleep(250);
        }
        throw new AssertionError("The Linux file host did not check in");
    }

    private Fixture startServer() throws Exception {
        return startServer("summer-project-files-" + UUID.randomUUID(), true);
    }

    private Fixture startServer(String database, boolean initialize) throws Exception {
        var keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Path store = temp.resolve("tls.p12"), pem = temp.resolve("ca.pem");
        if (!Files.isRegularFile(store)) {
            shell(keytool, "-genkeypair", "-alias", "suite", "-dname", "CN=localhost", "-keyalg", "RSA",
                    "-validity", "2", "-ext", "SAN=DNS:localhost,DNS:host.docker.internal,IP:127.0.0.1",
                    "-storetype", "PKCS12", "-keystore", store.toString(), "-storepass", PASSWORD);
            shell(keytool, "-exportcert", "-alias", "suite", "-rfc", "-keystore", store.toString(),
                    "-storepass", PASSWORD, "-file", pem.toString());
        }

        if (initialize) {
            // The fixture gives each test a generated database in its own ephemeral MySQL container.
            try (var connection = DriverManager.getConnection(databaseUrl("mysql"), "root", DATABASE_PASSWORD);
                    var statement = connection.createStatement()) {
                statement.executeUpdate("CREATE DATABASE `" + databaseName(database) + "`");
            }
        }
        var arguments = new java.util.ArrayList<>(List.of(
                "--spring.config.location=optional:classpath:/summer-file-runtime-isolated/",
                "--spring.main.banner-mode=off", "--server.port=0", "--server.address=127.0.0.1",
                "--server.ssl.enabled=true", "--server.ssl.key-store=" + store,
                "--server.ssl.key-store-password=" + PASSWORD, "--server.ssl.key-store-type=PKCS12",
                "--spring.flyway.enabled=false", "--spring.jpa.hibernate.ddl-auto=" + (initialize ? "create" : "none"),
                "--spring.jpa.open-in-view=false", "--summer.mvc.enabled=true",
                "--spring.data.redis.host=127.0.0.1", "--spring.data.redis.port=" + redisPort,
                "--summer.storage.s3.endpoint=" + objectEndpoint(), "--summer.storage.root=" + temp.resolve("local-store"),
                "--fixture.database=" + database,
                "--summer.sample.security.master-key=" + MASTER_KEY, "--logging.level.root=ERROR"));
        var context = new SpringApplicationBuilder(Server.class)
                .sources(Class.forName("com.abluepoint.summer.sample.validation.RequestFieldStyles"),
                        Class.forName("com.abluepoint.summer.sample.storage.StorageConfiguration"),
                        Class.forName("com.abluepoint.summer.sample.storage.ManagedFileStorageService"),
                        Class.forName("com.abluepoint.summer.sample.storage.S3FileStorage"),
                        Class.forName("com.abluepoint.summer.sample.storage.LocalFileStorage"))
                .run(arguments.toArray(String[]::new));
        try {
            if (initialize) {
                // Apply the production grant schema to the isolated database where Hibernate
                // generated the existing tables before the fixture server bound its port.
                var db = context.getBean(JdbcTemplate.class);
                db.execute("drop table summer_project_file_member");
                db.execute("drop table summer_project_file_grant");
                new ResourceDatabasePopulator(new ClassPathResource(
                        "db/migration/mysql/V1_0_5__project_file_grants.sql")).execute(context.getBean(DataSource.class));
                db.execute("alter table summer_project_file_grant rename column enterprise_id to tenant_id");
                seedMemberships(db);
            }
            var keys = KeyStore.getInstance("PKCS12");
            try (var stream = Files.newInputStream(store)) {
                keys.load(stream, PASSWORD.toCharArray());
            }
            var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(keys);
            var tls = SSLContext.getInstance("TLS");
            tls.init(null, trust.getTrustManagers(), null);
            var client = HttpClient.newBuilder().sslContext(tls).connectTimeout(Duration.ofSeconds(3)).build();
            int port = ((WebServerApplicationContext) context).getWebServer().getPort();
            return new Fixture(context, client, port, pem, database);
        } catch (Exception failed) {
            context.close();
            throw failed;
        }
    }

    private static void seedMemberships(JdbcTemplate jdbc) {
            jdbc.execute("create table summer_enterprise (enterprise_id varchar(64) primary key, name varchar(200), status varchar(20), code varchar(64), version bigint)");
            jdbc.execute("create table summer_tenant (tenant_id varchar(64) primary key, customer_id varchar(64), status varchar(20))");
            jdbc.execute("create table summer_customer (customer_id varchar(64) primary key, customer_type varchar(16), enterprise_id varchar(64), personal_account_id bigint)");
            jdbc.execute("create table summer_tenant_member (tenant_id varchar(64), subject varchar(64), status varchar(20), member_id varchar(64))");
            jdbc.execute("create table summer_enterprise_group_member (tenant_id varchar(64), group_id varchar(64), member_id varchar(64))");
            jdbc.execute("create table summer_auth_user (username varchar(64) primary key, active boolean, id bigint auto_increment unique)");
            for (String tenant : List.of(TENANT, SHARED)) {
                jdbc.update("insert into summer_tenant values (?,?,'ACTIVE')", tenant, tenant);
                jdbc.update("insert into summer_customer values (?,'ENTERPRISE',?,null)", tenant, tenant);
                jdbc.update("insert into summer_enterprise(enterprise_id,name,status) values (?, ?, 'ACTIVE')", tenant, tenant);
            }
            for (String member : List.of("fixture-writer", "fixture-reader", "fixture-outsider")) {
                jdbc.update("insert into summer_auth_user(username,active) values (?, true)", member);
                for (String tenant : List.of(TENANT, SHARED)) {
                    jdbc.update("insert into summer_tenant_member values (?, ?, 'ACTIVE', ?)", tenant, member, member);
                }
            }
    }

    private static String databaseName(String database) {
        if (!database.matches("summer-project-files-[a-f0-9-]+")) throw new IllegalArgumentException("Non-fixture database");
        return database.replace('-', '_');
    }

    private static String databaseUrl(String database) {
        return "jdbc:mysql://127.0.0.1:" + databasePort + "/" + database
                + "?sslMode=DISABLED&allowPublicKeyRetrieval=true&connectTimeout=1500&socketTimeout=10000";
    }

    private static String objectEndpoint() {
        return "http://127.0.0.1:" + objectPort;
    }

    private static int mappedPort(String name, int intern) throws Exception {
        String endpoint = shell("docker", "port", name, intern + "/tcp");
        assertThat(endpoint).startsWith("127.0.0.1:");
        return Integer.parseInt(endpoint.substring(endpoint.lastIndexOf(':') + 1));
    }

    private static void cleanContainer(String container) throws Exception {
        var cleanup = new ProcessBuilder("docker", "rm", "-f", container)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        assertThat(cleanup.waitFor(10, TimeUnit.SECONDS)).isTrue();
    }

    private static String shell(String... command) throws Exception {
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            if (!process.waitFor(15, TimeUnit.SECONDS)) throw new AssertionError("Fixture command timed out");
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            assertThat(process.exitValue()).as("Fixture command %s", command[0]).isZero();
            return output;
        } finally {
            if (process.isAlive()) process.toHandle().destroyForcibly();
        }
    }

    private static ProjectRef reference(String tenant, RuntimeConnectionService.Credential enrolled) {
        return new ProjectRef(tenant, UUID.fromString(enrolled.runtime().id()), UUID.randomUUID());
    }

    private static Authentication actor(String name) {
        return UsernamePasswordAuthenticationToken.authenticated(name, null, List.of());
    }

    private record Fixture(ConfigurableApplicationContext context, HttpClient http, int port, Path pem, String database)
            implements AutoCloseable {
        RuntimeConnectionService connections() { return context.getBean(RuntimeConnectionService.class); }
        ProjectFiles files() { return context.getBean(ProjectFiles.class); }
        RuntimeConnectionService.Credential register(String tenant, String name) {
            var created = connections().create(tenant, new RuntimeConnectionController.Create(name, "OTHER", null, null, null, null),
                    actor("fixture-writer"));
            context.getBean(JdbcTemplate.class).update("""
                    insert into summer_agent_runtime_member(runtime_id,tenant_id,member_id)
                    select ?,tenant_id,member_id from summer_tenant_member where tenant_id=?
                    """, created.runtime().id(), tenant);
            return created;
        }
        HttpResponse<String> manage(String path, Object input) throws Exception {
            var builder = HttpRequest.newBuilder(URI.create("https://localhost:" + port + path))
                    .timeout(Duration.ofSeconds(6));
            if (input != null) {
                builder.header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(input)));
            }
            return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        }
        HttpResponse<byte[]> post(String runtime, String token, boolean files, String id, String body) throws Exception {
            var uri = URI.create("https://localhost:" + port
                    + RuntimeCheckInController.CHECK_IN.replace("{runtimeId}", runtime));
            var builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(6));
            if (token != null) builder.header("Authorization", "Bearer " + token);
            if (files) builder.header(RuntimeCheckInController.FILES_PROTOCOL, "1");
            if (id != null) builder.header(RuntimeCheckInController.FILE_REQUEST_ID, id)
                    .header("Content-Type", "application/octet-stream");
            return http.send(builder.POST(body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
        }
        @Override public void close() {
            http.close();
            context.close();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = {RuntimeConnection.class, FileStoreManager.class})
    @EnableJpaRepositories(basePackageClasses = FileStoreManager.class)
    @Import({JpaQueries.class, RemoteCodexChannel.class, RuntimeConnectionService.class, RuntimeCheckInController.class, RuntimeCheckInSecurity.class,
            ConnectedProjectFilesConfiguration.class, RuntimeAccess.class, CloudProjectFiles.class, ProjectFileGrants.class,
            ProjectFileGrantController.class,
            com.abluepoint.summer.sample.storage.DefaultFileStoreManager.class})
    static class Server {
        @Bean
        PermissionManagementGuard projectGrantManagementAccess() {
            return mock(PermissionManagementGuard.class);
        }

        @Bean
        DataSource isolatedDataSource(@Value("${fixture.database}") String database) {
            return new DriverManagerDataSource(databaseUrl(databaseName(database)), "root", DATABASE_PASSWORD);
        }

        @Bean
        BusinessResourceAccess runtimeManagementAccess() {
            BusinessResourceAccess access = mock(BusinessResourceAccess.class);
            when(access.requirePreservingDenial(any(), any(), any(), eq("enterprise.agent-runtimes.write")))
                    .thenReturn(true);
            when(access.requirePreservingDenial(any(), any(), any(), eq("enterprise.agent-runtimes.read"),
                    eq("enterprise.agent-runtimes.write"))).thenReturn(true);
            return access;
        }

        @Bean
        AuthorizationService memberships(JpaQueries db) {
            ManagedConsumerAccess modes = mock(ManagedConsumerAccess.class);
            when(modes.managed(Domain.tenant(TENANT))).thenReturn(true);
            when(modes.managed(Domain.tenant(SHARED))).thenReturn(true);
            return new AuthorizationService(modes, db, null);
        }
    }
}
