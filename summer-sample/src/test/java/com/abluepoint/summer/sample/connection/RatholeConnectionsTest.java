package com.abluepoint.summer.sample.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.abluepoint.summer.common.error.SummerException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

class RatholeConnectionsTest {
    @Test
    void issuesSharedServiceConfigurationOnlyAfterValidApproval() {
        var db = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2)
                .addScripts("classpath:db/migration/mysql/V224__rathole_connections.sql",
                        "classpath:db/migration/mysql/V225__rathole_configuration_push.sql")
                .build();
        try {
            var connections = new RatholeConnections(new JdbcTemplate(db), new RatholeManagementOrigins(""), "test-master-key");
            var server = connections.createServer("Server", "127.0.0.1:2333", "wss://example.test/tunnel", true, null);
            var client = connections.createClient(server.id(), "Client", "127.0.0.1:8080", "tcp", null);
            String serverAuthorization = "Bearer " + server.deploymentToken();
            String clientAuthorization = "Bearer " + client.deploymentToken();
            var pending = connections.poll(clientAuthorization);
            var row = connections.inventory().clients().getFirst();

            assertThat(pending.state()).isEqualTo("PENDING");
            assertThat(pending.pairingCode()).matches("[0-9]{8}");
            assertThat(pending.toml()).isNull();
            assertThat(connections.poll(serverAuthorization).toml()).doesNotContain("token =");
            String wrongCode = pending.pairingCode().startsWith("0") ? "10000000" : "00000000";
            assertThatThrownBy(() -> connections.review(client.id(), row.version(), "APPROVE", wrongCode,
                    "127.0.0.1", 2334, "reviewer")).isInstanceOfSatisfying(SummerException.class,
                    error -> assertThat(error.errorCode()).isEqualTo(ConnectionError.INVALID));

            connections.review(client.id(), row.version(), "APPROVE", pending.pairingCode(),
                    "127.0.0.1", 2334, "reviewer");
            String clientToml = connections.poll(clientAuthorization).toml();
            String serverToml = connections.poll(serverAuthorization).toml();
            assertThat(clientToml).contains("tls = true", "path = \"/tunnel\"");
            assertThat(serverToml).contains("bind_addr = \"127.0.0.1:2334\"",
                    clientToml.lines().filter(line -> line.startsWith("token = ")).findFirst().orElseThrow());

            var approved = connections.inventory().clients().getFirst();
            connections.review(client.id(), approved.version(), "REVOKE", null, null, null, "reviewer");
            assertThat(connections.poll(clientAuthorization).toml()).isNull();
            assertThat(connections.poll(serverAuthorization).toml()).doesNotContain("token =");
        } finally {
            db.shutdown();
        }
    }

    @Test
    void pushesOnlyAfterContactAndApprovalAndCanMigrateAnExistingToken() {
        var db = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2)
                .addScripts("classpath:db/migration/mysql/V224__rathole_connections.sql",
                        "classpath:db/migration/mysql/V225__rathole_configuration_push.sql")
                .build();
        try {
            var addresses = new RatholeManagementOrigins("http://127.0.0.1:8233,http://127.0.0.1:8234");
            var connections = new RatholeConnections(new JdbcTemplate(db), addresses, "test-master-key");
            var server = connections.createServer("Server", "127.0.0.1:2333", "wss://example.test/tunnel", true, null);
            var client = connections.createClient(server.id(), "Client", "127.0.0.1:8080", "tcp", "http://127.0.0.1:8234");
            assertThatThrownBy(() -> connections.updateServer(server.id(), 1, "Server", "127.0.0.1:2333",
                    "wss://example.test/tunnel", true, "http://127.0.0.1:8233", "invalid"))
                    .isInstanceOf(SummerException.class);
            connections.updateServer(server.id(), 1, "Server", "127.0.0.1:2333",
                    "wss://example.test/tunnel", true, "http://127.0.0.1:8233", server.deploymentToken());
            assertThatThrownBy(() -> connections.poll("Bearer " + server.deploymentToken()))
                    .isInstanceOfSatisfying(SummerException.class,
                            error -> assertThat(error.errorCode()).isEqualTo(ConnectionError.UNAUTHORIZED));
            var first = connections.configurationSnapshot();
            assertThat(first).hasSize(2);
            var offer = first.getLast();
            assertThat(connections.managementToken(first.getFirst().target())).isEqualTo(server.deploymentToken());
            assertThat(connections.managementToken(offer.target())).isEqualTo(client.deploymentToken());
            assertThat(offer.config().state()).isEqualTo("WAITING");
            connections.recordDelivery(offer, "UNREACHABLE");
            assertThat(connections.inventory().clients().getFirst().state()).isEqualTo("WAITING");
            connections.recordDelivery(offer, null);
            var pending = connections.configurationSnapshot().getLast();
            assertThat(pending.revision()).isGreaterThan(offer.revision());
            assertThat(pending.config().state()).isEqualTo("PENDING");
            assertThat(pending.config().toml()).isNull();
            connections.review(client.id(), pending.target().version(), "APPROVE", pending.config().pairingCode(),
                    "127.0.0.1", 2334, "reviewer");
            var approved = connections.configurationSnapshot();
            assertThat(approved.getLast().config().state()).isEqualTo("READY");
            assertThat(approved.getFirst().config().toml()).contains("127.0.0.1:2334");
            connections.review(client.id(), approved.getLast().target().version(), "REVOKE", null, null, null, "reviewer");
            var revoked = connections.configurationSnapshot();
            assertThat(revoked.getLast().config().state()).isEqualTo("REVOKED");
            assertThat(revoked.getFirst().config().toml()).doesNotContain("127.0.0.1:2334");
            assertThat(revoked.getFirst().revision()).isGreaterThan(approved.getFirst().revision());
        } finally {
            db.shutdown();
        }
    }

    @Test
    void savesManagementAndForwardingIndependentlyAndKeepsApprovalWhenRotatingManagementToken() {
        var db = new EmbeddedDatabaseBuilder().setType(EmbeddedDatabaseType.H2)
                .setName("rathole-" + UUID.randomUUID() + ";MODE=MySQL")
                .addScripts("classpath:db/migration/mysql/V224__rathole_connections.sql",
                        "classpath:db/migration/mysql/V225__rathole_configuration_push.sql",
                        "classpath:db/migration/mysql/V226__separate_rathole_configuration.sql")
                .build();
        try {
            var addresses = new RatholeManagementOrigins("http://127.0.0.1:8233,http://127.0.0.1:8234");
            var connections = new RatholeConnections(new JdbcTemplate(db), addresses, "test-master-key");
            var server = connections.createServer("Server", null, null, false, "http://127.0.0.1:8233");
            var client = connections.createClient(null, "Client", null, null, "http://127.0.0.1:8234");

            var managementOnly = connections.configurationSnapshot();
            assertThat(managementOnly.getFirst().config().state()).isEqualTo("DISABLED");
            assertThat(connections.serverOptions()).isEmpty();
            connections.recordDelivery(managementOnly.getLast(), null);
            assertThat(connections.clients().getFirst().state()).isEqualTo("WAITING");
            assertThat(connections.reviewRequests()).isEmpty();
            assertThatThrownBy(() -> connections.updateClientForwarding(client.id(), 1, server.id(), "127.0.0.1:8080", "tcp"))
                    .isInstanceOf(SummerException.class);

            connections.updateServerForwarding(server.id(), 1, "127.0.0.1:2333", "wss://example.test/tunnel", true);
            connections.updateClientForwarding(client.id(), 1, server.id(), "127.0.0.1:8080", "tcp");
            connections.recordDelivery(connections.configurationSnapshot().getLast(), null);
            var request = connections.configurationSnapshot().getLast();
            assertThat(connections.reviewRequests()).singleElement().satisfies(review -> {
                assertThat(review.state()).isEqualTo("PENDING");
                assertThat(review.serverId()).isEqualTo(server.id());
            });
            connections.review(client.id(), request.target().version(), "APPROVE", request.config().pairingCode(),
                    "127.0.0.1", 2334, "reviewer");

            var approved = connections.clients().getFirst();
            connections.updateManagement(false, client.id(), approved.version(), "Renamed", approved.managementUrl(), null);
            var edited = connections.clients().getFirst();
            var rotated = connections.rotateManagementToken(false, client.id(), edited.version());
            var ready = connections.configurationSnapshot().getLast();
            assertThat(rotated.deploymentToken()).isNotEqualTo(client.deploymentToken());
            assertThat(connections.managementToken(ready.target())).isEqualTo(rotated.deploymentToken());
            assertThat(ready.config().toml()).contains("127.0.0.1:8080", "path = \"/tunnel\"");
            assertThat(connections.clients().getFirst().forwardPort()).isEqualTo(2334);
            assertThat(connections.reviewRequests().getFirst().state()).isEqualTo("APPROVED");
            assertThatThrownBy(() -> connections.updateClientForwarding(client.id(), approved.version(), server.id(),
                    "127.0.0.1:8081", "tcp")).isInstanceOf(SummerException.class);

            var current = connections.clients().getFirst();
            connections.review(client.id(), current.version(), "REVOKE", null, null, null, "reviewer");
            connections.reapply(client.id(), current.version() + 1);
            connections.recordDelivery(connections.configurationSnapshot().getLast(), null);
            assertThat(connections.reviewRequests().getFirst().state()).isEqualTo("PENDING");
        } finally {
            db.shutdown();
        }
    }


    @Test
    void storesRoleSpecificCredentialsForConfiguredPasswordsAndMigratesExistingManagement() {
        var db = new EmbeddedDatabaseBuilder().setType(EmbeddedDatabaseType.H2)
                .setName("rathole-" + UUID.randomUUID() + ";MODE=MySQL")
                .addScripts("classpath:db/migration/mysql/V224__rathole_connections.sql",
                        "classpath:db/migration/mysql/V225__rathole_configuration_push.sql",
                        "classpath:db/migration/mysql/V226__separate_rathole_configuration.sql")
                .build();
        try {
            String serverOrigin = "http://127.0.0.1:8233";
            String clientOrigin = "http://127.0.0.1:8234";
            String password = " 管理密码 with spaces ";
            var connections = new RatholeConnections(new JdbcTemplate(db),
                    new RatholeManagementOrigins(serverOrigin + "," + clientOrigin), "test-master-key");
            var server = connections.createServer("Server", "127.0.0.1:2333", "ws://example.test/tunnel", true,
                    serverOrigin, password);
            var client = connections.createClient(server.id(), "Client", "127.0.0.1:8080", "tcp", null);
            assertThat(server.deploymentToken()).isNull();
            connections.updateManagement(false, client.id(), 1, "Client", clientOrigin, null, password);

            var snapshot = connections.configurationSnapshot();
            var serverCredential = connections.managementToken(snapshot.getFirst().target());
            var clientCredential = connections.managementToken(snapshot.getLast().target());
            assertThat(serverCredential).matches("s_[0-9a-f]{64}");
            assertThat(clientCredential).matches("c_[0-9a-f]{64}").isNotEqualTo(client.deploymentToken());
            assertThat(serverCredential.substring(2)).isNotEqualTo(clientCredential.substring(2));
            assertThatThrownBy(() -> connections.poll("Bearer " + client.deploymentToken()))
                    .isInstanceOf(SummerException.class);

            connections.recordDelivery(snapshot.getLast(), null);
            var pending = connections.configurationSnapshot().getLast();
            connections.review(client.id(), pending.target().version(), "APPROVE", pending.config().pairingCode(),
                    "127.0.0.1", 2334, "reviewer");
            var approved = connections.clients().getFirst();
            connections.updateManagement(false, client.id(), approved.version(), "Client", clientOrigin, null,
                    "replacement management password");
            var changed = connections.configurationSnapshot().getLast();
            assertThat(connections.managementToken(changed.target())).isNotEqualTo(clientCredential);
            assertThat(changed.config().toml()).contains("127.0.0.1:8080");
            assertThat(connections.clients().getFirst().state()).isEqualTo("APPROVED");
        } finally {
            db.shutdown();
        }
    }

}
