package com.abluepoint.summer.sample.connection;

import com.abluepoint.summer.sample.testsupport.JpaFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.filter.CachedBodyFilter;
import com.abluepoint.summer.mvc.interceptor.FieldValidationInterceptor;
import com.abluepoint.summer.mvc.support.SummerResponseBodyAdvice;
import com.abluepoint.summer.mvc.validate.FieldValuesArgumentResolver;
import com.abluepoint.summer.mvc.validate.StyleRegistry;
import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

class RatholeConnectionsTest {
    @org.junit.jupiter.api.AutoClose
    private final JpaFixture jpa = new JpaFixture();
    private static final String URL = "wss://summer.example.test/message";
    private static final String ORIGIN = "http://127.0.0.1:8234";
    private static final String MIGRATION = "db/fixtures/mysql/V240__separate_rathole_pairing_and_forwarding.sql";
    private static final String REMARK_MIGRATION = "db/migration/mysql/V1_0_15__rathole_forward_remark.sql";
    private static final String NAME = "Office client";
    private static final String PURPOSE = "Office inventory";
    private static final String PASSWORD = " 本机 management password ";

    @Test
    void reportsIndependentRuntimeForwardsAndReusesEachRuleOnRetry() {
        var db = database(true);
        try {
            var service = connections(db, "runtime-test-key");
            var server = service.createServer("local", "127.0.0.1:18682", URL, true, null);
            var client = service.createClient(null, NAME, null, null, ORIGIN, PASSWORD);
            service.applyPair(client.id(), 1, server.id(), null, NAME, PURPOSE);
            var first = UUID.randomUUID().toString();
            assertThatThrownBy(() -> service.reportRuntimeForward(client.id(), first, "127.0.0.1:18686"))
                    .isInstanceOf(SummerException.class);
            service.recordDelivery(service.configurationSnapshot().getFirst(), null);
            var review = service.reviewRequests().getFirst();
            service.review(review.id(), review.version(), "APPROVE", "reviewer");

            var one = service.reportRuntimeForward(client.id(), first, "127.0.0.1:18686");
            var two = service.reportRuntimeForward(client.id(), UUID.randomUUID().toString(), "127.0.0.1:18687");
            assertThat(one.address()).isNotEqualTo(two.address());
            assertThat(service.reportRuntimeForward(client.id(), first, "127.0.0.1:18686")).isEqualTo(one);
            assertThat(service.forwards(true)).hasSize(2);
            assertThat(service.forwards(false)).hasSize(2);
            assertThat(service.selectedRuntimeForward(client.id(), one.id(), first)).isEqualTo(one);
            assertThat(service.selectedRuntimeForward(client.id(), one.id(), UUID.randomUUID().toString())).isNull();

            var managedRule = service.forwards(true).stream().filter(rule -> rule.id().equals(one.id())).findFirst().orElseThrow();
            service.saveForward(true, server.id(), managedRule.id(), managedRule.version(), client.id(),
                    managedRule.name(), managedRule.protocol(), managedRule.address(), "  本机执行通道  ");
            var reported = service.reportRuntimeForward(client.id(), first, "127.0.0.1:18686");
            assertThat(reported.id()).isEqualTo(one.id());
            assertThat(service.reportRuntimeForward(client.id(), first, "127.0.0.1:18686")).isEqualTo(reported);
            assertThat(service.forwards(true)).filteredOn(rule -> rule.id().equals(one.id())).singleElement()
                    .satisfies(rule -> assertThat(rule.remark()).isEqualTo("本机执行通道"));

            var named = service.saveForward(true, server.id(), null, null, client.id(), "manual", "tcp", "127.0.0.1:18710");
            assertThat(service.selectedRuntimeForward(client.id(), named, first)).isNull();
            assertThat(service.appServerForwardOptions()).extracting(RatholeConnections.Forward::id).doesNotContain(named);
            service.saveForward(false, client.id(), null, null, client.id(), "manual", "tcp", "127.0.0.1:18711");
            assertThat(service.selectedRuntimeForward(client.id(), named, first).address()).isEqualTo("127.0.0.1:18710");
            assertThat(service.appServerForwardOptions()).extracting(RatholeConnections.Forward::id).contains(named);
        } finally {
            db.shutdown();
        }
    }

    @Test
    void normalizesHttpAndHttpsManagementOrigins() {
        assertThat(RatholeManagementOrigins.normalize("http://rathole-server:8443/"))
                .isEqualTo("http://rathole-server:8443");
        assertThat(RatholeManagementOrigins.normalize("HTTPS://rathole-server:443/"))
                .isEqualTo("https://rathole-server");
        for (String invalid : List.of("ftp://rathole-server:8443", "http://rathole-server:8443/v1/config",
                "https://user@rathole-server:8443", "http://rathole-server:8443?x=1")) {
            assertThatThrownBy(() -> RatholeManagementOrigins.normalize(invalid)).isInstanceOf(SummerException.class);
        }
    }

    @Test
    void pairsByNameAndPurposeAndConfiguresEachSideSeparately() throws Exception {
        var localDb = database(true);
        var remoteDb = database(true);
        try {
            var local = connections(localDb, "local-key");
            var remote = connections(remoteDb, "remote-key");
            var server = remote.createServer("ECS", "0.0.0.0:2333", URL, true, null);
            var client = local.createClient(null, NAME, null, null, ORIGIN, PASSWORD);
            String clientRule = local.saveForward(false, client.id(), null, null, null, "inventory", "tcp",
                    "host.docker.internal:8090");
            assertThat(local.peerTargets()).isEmpty();
            assertThat(local.reviewRequests()).isEmpty();
            local.applyPair(client.id(), 1, null, URL, NAME, PURPOSE);
            assertThat(local.peerTargets()).isEmpty();
            local.recordDelivery(local.configurationSnapshot().getFirst(), null);
            var target = local.peerTargets().getFirst();
            String proof = "Bearer " + local.peerProof(target);
            var json = new ObjectMapper();
            var fields = new RatholeConnectionFields();
            var mvc = mvc(new RatholeAgentController(remote), json, Map.of("ratholeId", fields.ratholeId(),
                    "ratholeName", fields.ratholeName(), "ratholeUrl", fields.ratholeUrl(),
                    "ratholePurpose", fields.ratholePurpose(), "ratholePeerAction", fields.ratholePeerAction(),
                    "ratholeProtocol", fields.ratholeProtocol(), "ratholeEnabled", fields.ratholeEnabled()));
            var response = mvc.perform(post(RatholeAgentController.PAIRING + "/{id}", target.requestId())
                    .header("Authorization", proof).contentType("application/json")
                    .content(json.writeValueAsBytes(Map.of("name", NAME, "purpose", PURPOSE, "remoteUrl", URL))))
                    .andExpect(status().isOk()).andReturn().getResponse();
            assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
            var pending = json.readValue(response.getContentAsByteArray(),
                    new TypeReference<ApiResponse<RatholeConnections.PeerStatus>>() {}).data();
            assertThat(pending.state()).isEqualTo("PENDING");
            assertThat(pending.token()).isNull();
            assertThat(pending.rules()).isNull();
            local.recordPeer(target, pending);
            assertThat(local.configurationSnapshot().getFirst().config().toml()).isNull();
            assertThatThrownBy(() -> remote.acceptPeer(target.requestId(), URL, NAME, PURPOSE, "SYNC",
                    "Bearer p_" + "0".repeat(64))).isInstanceOf(SummerException.class);
            var pair = remote.reviewRequests().getFirst();
            assertThat(pair.name()).isEqualTo(NAME);
            assertThat(pair.purpose()).isEqualTo(PURPOSE);
            var admin = mvc(new RatholeRoleConfigurationController(remote, new RatholePeerOrigins(""),
                    mock(BusinessResourceAccess.class)),
                    json, Map.of("ratholeId", fields.ratholeId(), "ratholeVersion", fields.ratholeVersion(),
                    "ratholeDecision", fields.ratholeDecision(), "ratholeEnabled", fields.ratholeEnabled()));
            admin.perform(post("/api/v1/platform/rathole-connections/servers/reviews/{id}", pair.id())
                    .principal(new UsernamePasswordAuthenticationToken("reviewer", null))
                    .contentType("application/json")
                    .content(json.writeValueAsBytes(Map.of("version", pair.version(), "decision", "APPROVE"))))
                    .andExpect(status().isOk());
            var granted = send(local, remote, target);
            assertThat(granted.state()).isEqualTo("APPROVED");
            assertThat(granted.rules()).isNull();
            assertThat(remote.acceptPeer(target.requestId(), URL, NAME, PURPOSE, "SYNC", proof, true).rules()).isEmpty();
            assertThat(local.configurationSnapshot().getFirst().config().toml()).contains("host.docker.internal:8090");
            assertThat(remote.poll("Bearer " + server.deploymentToken()).toml()).doesNotContain("connection_");

            String serverRule = remote.saveForward(true, server.id(), null, null, pair.id(),
                    "inventory", "tcp", "127.0.0.1:5217");
            mvc.perform(post(RatholeAgentController.PAIRING + "/{id}", target.requestId())
                    .header("Authorization", proof).contentType("application/json")
                    .content(json.writeValueAsBytes(Map.of("name", NAME, "purpose", PURPOSE, "remoteUrl", URL,
                            "includeRules", true, "action", "SYNC"))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.state").value("APPROVED"))
                    .andExpect(jsonPath("$.data.rules.length()").value(1))
                    .andExpect(jsonPath("$.data.rules[0].name").value("inventory"))
                    .andExpect(jsonPath("$.data.rules[0].protocol").value("tcp"))
                    .andExpect(jsonPath("$.data.rules[0].address").doesNotExist());
            assertThat(remote.clients()).isEmpty();
            assertThat(remote.forwards(false)).isEmpty();
            String runtimeId = UUID.randomUUID().toString();
            assertThat(remote.selectedRuntimeForward(pair.id(), serverRule, runtimeId))
                    .isEqualTo(new RatholeConnections.RuntimeForward(serverRule, "127.0.0.1:5217", 1));
            String forwardsPath = "/api/v1/platform/rathole-connections/servers/forwards";
            String udpRule = remote.saveForward(true, server.id(), null, null, pair.id(), "udp_rule", "udp", "127.0.0.1:5219");
            admin.perform(get(forwardsPath)).andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2));
            admin.perform(get(forwardsPath).param("appServerOnly", "true")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].id").value(serverRule));
            admin.perform(get("/api/v1/platform/rathole-connections/servers/reviews")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[0].id").value(pair.id())).andExpect(jsonPath("$.data[0].enabled").value(true));
            remote.deleteForward(true, server.id(), udpRule, 1);
            var clientToml = local.configurationSnapshot().getFirst().config().toml();
            assertThat(clientToml).contains("path = \"/message\"", "_inventory_tcp]");
            assertThat(remote.poll("Bearer " + server.deploymentToken()).toml())
                    .contains("127.0.0.1:5217", "_inventory_tcp]", "token = \"" + granted.token() + "\"")
                    .doesNotContain("host.docker.internal");
            assertThatThrownBy(() -> remote.saveForward(true, server.id(), null, null, pair.id(),
                    "other", "tcp", "127.0.0.1:5217")).isInstanceOf(SummerException.class);
            local.saveForward(false, client.id(), clientRule, 1L, null, "inventory", "tcp",
                    "host.docker.internal:8091");
            assertThat(local.clients().getFirst().state()).isEqualTo("APPROVED");
            assertThat(local.configurationSnapshot().getFirst().config().toml()).contains(":8091");
            remote.saveForward(true, server.id(), serverRule, 1L, pair.id(), "inventory", "tcp", "0.0.0.0:5218");
            assertThat(remote.poll("Bearer " + server.deploymentToken()).toml()).contains("0.0.0.0:5218");
            assertThat(remote.selectedRuntimeForward(pair.id(), serverRule, runtimeId).address()).isEqualTo("127.0.0.1:5218");

            var beforeOutage = local.configurationSnapshot().getFirst();
            var past = Timestamp.from(Instant.now().minusSeconds(120));
            new JdbcTemplate(localDb).update("""
                    update summer_rathole_client set peer_seen_at=?,last_poll_at=? where id=?
                    """, past, past, client.id());
            new JdbcTemplate(remoteDb).update("update summer_rathole_client set peer_seen_at=? where id=?",
                    past, pair.id());
            local.recordPeer(target, null);
            remote.configurationSnapshot();
            var duringOutage = local.configurationSnapshot().getFirst();
            assertThat(duringOutage.revision()).isEqualTo(beforeOutage.revision());
            assertThat(duringOutage.config()).isEqualTo(beforeOutage.config());
            assertThat(local.peerTargets()).containsExactly(target);
            assertThat(remote.poll("Bearer " + server.deploymentToken()).toml()).contains(":5218");

            local.changeClientPair(client.id(), local.clients().getFirst().version(), "DISABLE");
            send(local, remote, local.peerTargets().getFirst());
            assertThat(remote.poll("Bearer " + server.deploymentToken()).toml()).doesNotContain(":5218");
            assertThat(local.configurationSnapshot().getFirst().config().toml()).isNull();
            local.changeClientPair(client.id(), local.clients().getFirst().version(), "ENABLE");
            send(local, remote, local.peerTargets().getFirst());
            assertThat(remote.poll("Bearer " + server.deploymentToken()).toml()).contains(":5218");

            var approved = remote.reviewRequests().getFirst();
            remote.review(approved.id(), approved.version(), "DISABLE", "reviewer");
            assertThat(remote.acceptPeer(target.requestId(), URL, NAME, PURPOSE, "SYNC", proof, true).rules()).isNull();
            send(local, remote, target);
            assertThat(local.clients().getFirst().state()).isEqualTo("DISABLED");
            assertThat(remote.forwards(true)).hasSize(1);
            assertThat(remote.appServerForwardOptions()).isEmpty();
            assertThat(remote.selectedRuntimeForward(pair.id(), serverRule, runtimeId)).isNull();
            assertThat(local.forwards(false)).hasSize(1);
            remote.review(approved.id(), approved.version() + 1, "ENABLE", "reviewer");
            send(local, remote, target);
            remote.deleteForward(true, server.id(), serverRule, 2);
            assertThat(remote.poll("Bearer " + server.deploymentToken()).toml()).doesNotContain(":5218");
            assertThat(remote.reviewRequests().getFirst().state()).isEqualTo("APPROVED");

            local.changeClientPair(client.id(), local.clients().getFirst().version(), "DELETE");
            var removal = local.peerTargets().getFirst();
            assertThat(removal.action()).isEqualTo("DELETE");
            assertThat(send(local, remote, removal).state()).isEqualTo("DELETED");
            assertThat(local.peerTargets()).isEmpty();
            assertThat(remote.reviewRequests()).isEmpty();
            assertThat(send(local, remote, target).state()).isEqualTo("DELETED");
            assertThat(local.forwards(false)).hasSize(1);
            local.deleteForward(false, client.id(), clientRule, 2);
            assertThat(local.forwards(false)).isEmpty();
        } finally {
            localDb.shutdown();
            remoteDb.shutdown();
        }
    }

    @Test
    void passwordIsReadableThroughTheManagementActionAndClearedOnDeletion() throws Exception {
        var database = database(true);
        try {
            var connections = connections(database, "key");
            var client = connections.createClient(null, NAME, null, null, ORIGIN, PASSWORD);
            var jdbc = new JdbcTemplate(database);
            assertThat(jdbc.queryForObject("select management_password from summer_rathole_client where id=?",
                    String.class, client.id())).doesNotContain(PASSWORD);
            var fields = new RatholeConnectionFields();
            var json = new ObjectMapper();
            var mvc = mvc(new RatholeRoleConfigurationController(connections, new RatholePeerOrigins(""),
                    mock(BusinessResourceAccess.class)),
                    json, Map.of("ratholeId", fields.ratholeId(), "ratholeVersion", fields.ratholeVersion()));
            String path = "/api/v1/platform/rathole-connections/clients/" + client.id() + "/management";
            var password = mvc.perform(post(path + "/password")).andExpect(status().isOk()).andReturn().getResponse();
            assertThat(password.getHeader("Cache-Control")).isEqualTo("no-store");
            assertThat(json.readTree(password.getContentAsByteArray()).path("data").path("password").asString())
                    .isEqualTo(PASSWORD);

            mvc.perform(delete(path).param("version", "1")).andExpect(status().isOk());
            assertThat(connections.clients()).isEmpty();
            assertThat(connections.configurationSnapshot().getFirst().config().state()).isEqualTo("DISABLED");
            connections.recordDelivery(connections.configurationSnapshot().getFirst(), null);
            assertThat(connections.configurationSnapshot()).isEmpty();
            assertThat(jdbc.queryForObject("select management_password from summer_rathole_client where id=?",
                    String.class, client.id())).isNull();
            assertThat(connections.createClient(null, NAME, null, null, ORIGIN, PASSWORD).id()).isNotEqualTo(client.id());
        } finally {
            database.shutdown();
        }
    }

    @Test
    void savesServerManagementAndListenerTogetherWithForwardingPermission() throws Exception {
        var database = database(true);
        try {
            var connections = connections(database, "key");
            var access = mock(BusinessResourceAccess.class);
            var fields = new RatholeConnectionFields();
            String root = "/api/v1/platform/rathole-connections/servers";
            when(access.requireHttp(Domain.platform(), null, "PUT", root + "/{id}/forwarding", "platform.capabilities.write"))
                    .thenReturn(false, true);
            var json = new ObjectMapper();
            var mvc = mvc(new RatholeRoleConfigurationController(connections, new RatholePeerOrigins(""), access), json,
                    Map.of("ratholeId", fields.ratholeId(), "ratholeVersion", fields.ratholeVersion(),
                            "ratholeName", fields.ratholeName(), "ratholeUrl", fields.ratholeUrl(),
                            "ratholeManagementPassword", fields.ratholeManagementPassword(),
                            "ratholeAddress", fields.ratholeAddress(), "ratholeEnabled", fields.ratholeEnabled(),
                            "ratholeDeploymentToken", fields.ratholeDeploymentToken()));
            var create = post(root + "/management").contentType("application/json").content(json.writeValueAsBytes(Map.of(
                    "name", "Local service", "managementUrl", "http://rathole-server:8443/", "password", PASSWORD,
                    "listenAddress", "127.0.0.1:2333", "remoteUrl", URL, "enabled", true)));
            assertThatThrownBy(() -> mvc.perform(create)).hasRootCauseInstanceOf(AccessDeniedException.class);
            assertThat(connections.servers()).isEmpty();
            mvc.perform(create).andExpect(status().isOk());
            var server = connections.servers().getFirst();
            assertThat(server.managementUrl()).isEqualTo("http://rathole-server:8443");
            assertThat(server.remoteUrl()).isEqualTo(URL);
            assertThat(server.enabled()).isTrue();

            mvc.perform(put(root + "/{id}/management", server.id()).contentType("application/json")
                    .content(json.writeValueAsBytes(Map.of("name", "Renamed service", "managementUrl", "http://rathole-server:8444",
                            "version", server.version(), "listenAddress", "127.0.0.1:2334", "remoteUrl", URL,
                            "enabled", false)))).andExpect(status().isOk());
            var edited = connections.servers().getFirst();
            assertThat(edited.name()).isEqualTo("Renamed service");
            assertThat(edited.managementUrl()).isEqualTo("http://rathole-server:8444");
            assertThat(edited.listenAddress()).isEqualTo("127.0.0.1:2334");
            assertThat(edited.remoteUrl()).isEqualTo(URL);
            assertThat(edited.enabled()).isFalse();
            assertThat(edited.version()).isEqualTo(server.version() + 1);
            mvc.perform(delete(root + "/{id}/forwarding", server.id()).param("version", Long.toString(edited.version())))
                    .andExpect(status().isMethodNotAllowed());
        } finally {
            database.shutdown();
        }
    }

    @Test
    void migratesApprovedRulesAndKeepsTheirServicePairing() {
        var database = database(false);
        try {
            var jdbc = new JdbcTemplate(database);
            String server = UUID.randomUUID().toString();
            String client = UUID.randomUUID().toString();
            String token = "a".repeat(64);
            jdbc.update("""
                    insert into summer_rathole_server(id,name,listen_address,remote_url,enabled,deploy_digest,version)
                    values(?,?,'0.0.0.0:2333',?,true,?,1)
                    """, server, "Existing server", URL, token);
            jdbc.update("""
                    insert into summer_rathole_client(id,server_id,name,local_address,protocol,deploy_digest,state,version,
                        request_nonce,forward_port,forward_host,peer_seen_at)
                    values(?,?,?,'host.docker.internal:8090','tcp',?,'APPROVED',1,?,5217,'127.0.0.1',?)
                    """, client, server, "Existing client", "b".repeat(64), UUID.randomUUID().toString(),
                    Timestamp.from(Instant.now()));
            long before = jdbc.queryForObject("select revision from summer_rathole_revision where id=1", Long.class);
            new ResourceDatabasePopulator(new ClassPathResource(MIGRATION), new ClassPathResource(REMARK_MIGRATION)).execute(database);
            var connections = connections(database, "key");
            assertThat(connections.clients().getFirst().state()).isEqualTo("APPROVED");
            assertThat(connections.reviewRequests().getFirst().state()).isEqualTo("APPROVED");
            assertThat(connections.forwards(true).getFirst()).satisfies(rule -> {
                assertThat(rule.name()).isEqualTo("default");
                assertThat(rule.address()).isEqualTo("127.0.0.1:5217");
            });
            assertThat(connections.forwards(false).getFirst().address()).isEqualTo("host.docker.internal:8090");
            assertThat(jdbc.queryForObject("select revision from summer_rathole_revision where id=1", Long.class))
                    .isEqualTo(before + 1);
        } finally {
            database.shutdown();
        }
    }

    private static RatholeConnections.PeerStatus send(RatholeConnections local, RatholeConnections remote,
                                                       RatholeConnections.PeerTarget target) {
        var reply = remote.acceptPeer(target.requestId(), target.remoteUrl(), target.name(), target.purpose(),
                target.action(), "Bearer " + local.peerProof(target));
        local.recordPeer(target, reply);
        return reply;
    }

    private RatholeConnections connections(EmbeddedDatabase db, String key) {
        return new RatholeConnections(jpa.open(db), key);
    }

    private static MockMvc mvc(Object controller, ObjectMapper json,
                               Map<String, com.abluepoint.summer.mvc.validate.Style> styles) {
        return MockMvcBuilders.standaloneSetup(controller).addFilters(new CachedBodyFilter())
                .addInterceptors(new FieldValidationInterceptor(new StyleRegistry(styles), 100, json))
                .setCustomArgumentResolvers(new FieldValuesArgumentResolver())
                .setControllerAdvice(new SummerResponseBodyAdvice(json, () -> "peer-test")).build();
    }

    private static EmbeddedDatabase database(boolean migrate) {
        var builder = new EmbeddedDatabaseBuilder().setType(EmbeddedDatabaseType.H2)
                .setName("rathole-" + UUID.randomUUID() + ";MODE=MySQL")
                .addScripts("classpath:db/fixtures/mysql/V224__rathole_connections.sql",
                        "classpath:db/fixtures/mysql/V225__rathole_configuration_push.sql",
                        "classpath:db/fixtures/mysql/V226__separate_rathole_configuration.sql",
                        "classpath:db/fixtures/mysql/V239__rathole_cross_instance_pairing.sql");
        if (migrate) builder.addScripts("classpath:" + MIGRATION, "classpath:" + REMARK_MIGRATION);
        return builder.build();
    }
}
