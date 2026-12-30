package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.sample.authorization.BusinessManagedAuthorizationTestFixture;
import com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture;
import com.abluepoint.summer.sample.resource.PluginConfigurationSource;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Path;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:pluginSettings;MODE=MySQL;DB_CLOSE_DELAY=0",
        "summer.plugin.enabled=true"})
@AutoConfigureMockMvc
@Import(CurrentManagedAuthorizationTestFixture.class)
@DirtiesContext
class PluginConfigurationHttpTest extends LedgerHttpFixture {
    @TempDir static Path store;
    static Bundle bundle;
    @Autowired PluginConfigurationSource source;

    @DynamicPropertySource static void configuration(DynamicPropertyRegistry props) throws Exception {
        bundle = fixture(props, store, "configured", "1.1.0");
    }

    @Test void configurationIsPublishedOnlyAndBoundToTheLiveOperationAndMember() throws Exception {
        install(bundle);
        var pluginRole = grants.grantInstalled(TENANT, MEMBER, op -> op.source().equals("OSGI"));
        try (var data = new BusinessManagedAuthorizationTestFixture(db, transactions, resources)) {
            data.configuration("ent-acme", "dictionaries", false, "operator");
            data.configuration("ent-acme", "system-parameters", false, "operator");
            createConfiguration();
            // An installed plugin and all OAuth scopes alone are insufficient.
            mvc.perform(settings()).andExpect(status().isForbidden());
            data.data("ent-acme", MEMBER, "dictionaries", "read", "TENANT_ALL");
            data.data("ent-acme", MEMBER, "system-parameters", "read", "TENANT_ALL");
            var configRole = grantReads();
            mvc.perform(member(get(URL + "/settings"), READ, DICTIONARY)).andExpect(status().isForbidden());
            mvc.perform(member(get(URL + "/settings"), READ, PARAMETER)).andExpect(status().isForbidden());
            verifySettings(12, 1);

            addCategory("mobile", "Mobile", 2);
            configure(PARAM + "/draft", """
                    {"value":5,"baseVersion":0,"idempotencyKey":"asset-draft"}
                    """, 201);
            verifySettings(12, 1);
            dictionaryVersion("publish", "{\"expectedVersion\":1}");
            configure(PARAM + "/publish", """
                    {"revision":1,"expectedVersion":0,"idempotencyKey":"asset-publish"}
                    """, 200);
            verifySettings(5, 2);
            mvc.perform(create("too-long", "mobile")).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.data.error.violations[0].field").value("name"));
            mvc.perform(create("phone", "mobile")).andExpect(status().isOk());
            dictionaryVersion("rollback", "{\"expectedVersion\":2,\"targetVersion\":1}");
            configure(PARAM + "/rollback", """
                    {"revision":0,"expectedVersion":1,"idempotencyKey":"asset-rollback"}
                    """, 200);
            verifySettings(12, 1);
            mvc.perform(create("phone", "mobile")).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.data.error.violations[0].field").value("category"));
            mvc.perform(create("longer", "desk")).andExpect(status().isOk());

            // The member has the same platform rights, but no plugin role in the other tenant.
            data.identity("TENANT:ent-beta", MEMBER);
            String other = URL.replace("ent-acme", "ent-beta") + "/settings";
            mvc.perform(member(get(other), READ, DICTIONARY, PARAMETER)).andExpect(status().isForbidden());
            mvc.perform(settings().header("X-Tenant-Id", "ent-beta")).andExpect(status().isForbidden());
            var beta = Domain.tenant("ent-beta");
            var betaRole = grants.grantInstalled(beta, MEMBER, op -> op.source().equals("OSGI") && op.method().equals("GET"));
            mvc.perform(member(get(other), READ, DICTIONARY, PARAMETER)).andExpect(status().isOk());
            grants.revoke(beta, MEMBER, betaRole);
            mvc.perform(member(get(other), READ, DICTIONARY, PARAMETER)).andExpect(status().isForbidden());
            verifySettings(12, 1);

            grants.revoke(Domain.platform(), MEMBER, configRole);
            mvc.perform(settings()).andExpect(status().isForbidden());
            mvc.perform(create("denied", "desk")).andExpect(status().isForbidden());
            grantReads();
            verifySettings(12, 1);
            data.revokeRead("ent-acme", MEMBER, "system-parameters");
            mvc.perform(settings()).andExpect(status().isForbidden());
            assertThat(db.queryForObject("select count(*) from cfg_asset", Integer.class)).isEqualTo(2);
            data.data("ent-acme", MEMBER, "system-parameters", "read", "TENANT_ALL");
            verifySettings(12, 1);
            data.revokeRead("ent-acme", MEMBER, "dictionaries");
            mvc.perform(settings()).andExpect(status().isForbidden());
            data.data("ent-acme", MEMBER, "dictionaries", "read", "TENANT_ALL");
            verifySettings(12, 1);
            db.update("update summer_system_parameter set status='INACTIVE',version=version+1 where parameter_key='asset.name.max-length'");
            mvc.perform(settings()).andExpect(status().isForbidden());
            db.update("update summer_system_parameter set status='ACTIVE',value_type='STRING',value_json='\"12\"',version=version+1 where parameter_key='asset.name.max-length'");
            mvc.perform(settings()).andExpect(status().isForbidden());
            db.update("update summer_system_parameter set value_type='INTEGER',value_json='121',version=version+1 where parameter_key='asset.name.max-length'");
            mvc.perform(settings()).andExpect(status().isForbidden());
            db.update("update summer_system_parameter set value_json='12',version=version+1 where parameter_key='asset.name.max-length'");
            verifySettings(12, 1);
            grants.revoke(TENANT, MEMBER, pluginRole);
            mvc.perform(settings()).andExpect(status().isForbidden());
            grants.grantInstalled(TENANT, MEMBER, op -> op.source().equals("OSGI"));
            verifySettings(12, 1);
            mvc.perform(change(post(BASE + "/plugin-data:disable"), 2)).andExpect(status().isOk());
            mvc.perform(settings()).andExpect(status().isForbidden());
        }
    }

    @Test void hostOnlyExportsExplicitlyReviewedNonSensitiveIntegerKeys() {
        var config = source.forCaller(null, null);
        for (var key : List.of("smtp.password", "other.timeout", "integration.pin"))
            assertThatThrownBy(() -> config.integer(key)).isInstanceOf(AccessDeniedException.class);
    }

}
