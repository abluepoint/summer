package com.abluepoint.summer.sample.dictionary;

import com.abluepoint.summer.sample.authorization.BusinessManagedAuthorizationTestFixture;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources;
import com.abluepoint.summer.sample.testsupport.NativeDatabaseEvidence;
import org.springframework.transaction.PlatformTransactionManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "spring.flyway.locations=classpath:db/migration/mysql",
        "spring.jpa.hibernate.ddl-auto=none"
})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DictionaryMySqlIntegrationTest {

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName(NativeDatabaseEvidence.claim(DictionaryMySqlIntegrationTest.class,
                    "summer_dictionary_" + java.util.UUID.randomUUID().toString().replace("-", "")));

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    MockMvc mockMvc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ManagedInterfaceResources interfaces;
    private BusinessManagedAuthorizationTestFixture managed;

    @org.junit.jupiter.api.AfterEach
    void releaseAuthorization() {
        if (managed != null) managed.close();
    }

    @Autowired BusinessDictionaryOptions options;

    @Test
    void businessChoicesUsePublishedGroupOrderAndKeepHistoricalLabels() {
        var data = options.read();
        assertThat(data.get("profile-gender")).extracting("value").containsExactly("male", "female", "other");
        assertThat(data.get("parameter").stream().filter(item -> item.enabled()).map(item -> item.value()))
                .containsExactly("active", "inactive");
        assertThat(data.get("activation").stream().filter(item -> item.enabled()).map(item -> item.value()))
                .containsExactly("active", "disabled");
        assertThat(data.get("activation")).anyMatch(item -> item.value().equals("frozen") && !item.enabled());
        assertThat(data).doesNotContainKey("menu-client");
    }

    @Test
    void flywayCreatesDictionaryTablesAndRealHttpReadUsesPublishedRows() throws Exception {
        managed = new BusinessManagedAuthorizationTestFixture(jdbcTemplate, transactions, interfaces);
        managed.configuration("ent-acme", "dictionaries", true, "dictionary-mysql-writer");
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from information_schema.tables where table_schema = database() and table_name in ('summer_dictionary_type','summer_dictionary_item')",
                Integer.class)).isEqualTo(2);

        mockMvc.perform(post("/api/dictionaries")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"mysql-segment","name":"MySQL Segment","published":false,"publicReadable":true,"enabled":true}
                                """)
                        .with(writer()))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/dictionaries/mysql-segment/items")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedDraftRevision":0,"value":"standard","label":"Standard","sortOrder":1,"enabled":true}
                                """)
                        .with(writer()))
                .andExpect(status().isOk());

        var draft = mockMvc.perform(get("/api/dictionaries/mysql-segment/draft").with(writer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.draftRevision").isNumber()).andReturn();
        var snapshot = com.jayway.jsonpath.JsonPath.parse(draft.getResponse().getContentAsString());
        Number revision = snapshot.read("$.data.draftRevision");
        Number effective = snapshot.read("$.data.effectiveRevision");
        mockMvc.perform(post("/api/dictionaries/mysql-segment/publish").with(writer())
                .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"expectedDraftRevision\":" + revision.longValue()
                        + ",\"expectedEffectiveRevision\":" + effective.longValue() + "}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/public/enterprises/ent-acme/dictionaries/mysql-segment"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].value").value("standard"));
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor writer() {
        return jwt().jwt(token -> token.subject("dictionary-mysql-writer").claim("scope", "platform.dictionary.read platform.dictionary.write")
                        .claim("enterprise_memberships", java.util.List.of(java.util.Map.of("enterpriseId", "ent-acme", "status", "ACTIVE")))
                        .claim("enterprise_capabilities", java.util.Map.of("ent-acme", java.util.List.of("platform.dictionary.write"))))
                .authorities(new SimpleGrantedAuthority("SCOPE_platform.dictionary.read"), new SimpleGrantedAuthority("SCOPE_platform.dictionary.write"));
    }
}
