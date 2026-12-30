package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.sample.authorization.BusinessManagedAuthorizationTestFixture;
import com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture;
import com.abluepoint.summer.sample.organization.OrganizationMembershipProvisioner;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import javax.sql.DataSource;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:pluginScope;MODE=MySQL;DB_CLOSE_DELAY=0",
        "summer.plugin.enabled=true"})
@AutoConfigureMockMvc
@Import({CurrentManagedAuthorizationTestFixture.class, PluginScopedHttpTest.TestPool.class})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class PluginScopedHttpTest extends LedgerHttpFixture {
    @TempDir static Path store;
    static Bundle bundle;
    @Autowired OrganizationMembershipProvisioner departments;
    @TestConfiguration(proxyBeanMethods = false)
    static class TestPool {
        @Bean(defaultCandidate = false) DataSource ledgerPool() {
            return new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        }
    }
    @Autowired @Qualifier("ledgerPool") DataSource separatePool;
    private String scopePermission;
    @Autowired JsonMapper mapper;

    @Override MockHttpServletRequestBuilder member(MockHttpServletRequestBuilder request, String... scopes) {
        return super.member(request,scopes).header("Idempotency-Key", UUID.randomUUID().toString());
    }

    private MockHttpServletRequestBuilder keyed(String key, String name) {
        var call = super.member(post(URL + "/create").contentType("application/json")
                .content(mapper.writeValueAsBytes(java.util.Map.of("name",name,"category","desk"))), WRITE, DICTIONARY, PARAMETER);
        return key == null ? call : call.header("Idempotency-Key",key);
    }

    @DynamicPropertySource static void configuration(DynamicPropertyRegistry props) throws Exception {
        bundle = fixture(props, store, "scoped", "2.0.0");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void realLinkedPermissionConstrainsQueriesCountsAndWritesForAllFourRanges(boolean separate) throws Exception {
        var business = separate ? new JdbcTemplate(separatePool) : db;
        install(bundle, separate ? "ledgerPool" : "dataSource");
        mvc.perform(get(BASE + "/plugin-data/diagnostic").with(actor("installer","platform.plugins.read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.database.resources[0].scope.owner").value("owner_id"))
                .andExpect(jsonPath("$.data.database.resources[0].scope.department").value("department_id"));
        if (separate) {
            assertThat(db.queryForObject("select count(*) from information_schema.tables where table_name='CFG_ASSET'",Integer.class)).isZero();
            assertThat(business.queryForObject("select count(*) from information_schema.tables where table_name='SUMMER_OP_LOG'",Integer.class)).isZero();
        }
        var installed = grants.grantInstalled(TENANT, MEMBER, op -> op.source().equals("OSGI"));
        String memberId = db.queryForObject("select member_id from summer_tenant_member where tenant_id=? and subject=?",
                String.class, TENANT.id(), MEMBER);
        departments.assign(TENANT.id(), memberId, "org-acme");
        try (var data = new BusinessManagedAuthorizationTestFixture(db, transactions, resources)) {
            data.configuration(TENANT.id(), "dictionaries", false, "operator");
            data.configuration(TENANT.id(), "system-parameters", false, "operator");
            createConfiguration();
            data.data(TENANT.id(), MEMBER, "dictionaries", "read", "TENANT_ALL");
            data.data(TENANT.id(), MEMBER, "system-parameters", "read", "TENANT_ALL");
            grantReads();
            business.update("""
                    insert into cfg_asset(tenant_id,id,name,version,owner_id,department_id) values
                    ('ent-acme','1','A',1,'ops','org-operations'),('ent-acme','2','B',1,?,'org-acme'),
                    ('ent-acme','3','C',1,'peer','org-acme'),('ent-acme','4','D',1,'dev','org-engineering'),
                    ('ent-beta','2','E',1,?,'org-acme')
                    """, MEMBER, MEMBER);
            mvc.perform(member(get(URL + "/list"), READ)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.total").value(0)).andExpect(jsonPath("$.data.items").isEmpty());
            mvc.perform(create("denied","desk")).andExpect(status().isForbidden());
            mvc.perform(member(delete(URL + "/2").param("version","1"), WRITE)).andExpect(status().isForbidden());

            // Use the production interface link shape. The actor must possess both permissions.
            data.data(TENANT.id(), MEMBER, "fixture-record-range","read","SELF");
            scopePermission = db.queryForObject("select permission_id from summer_permission_data_scope where domain_key=? "
                    + "and data_resource_key='fixture-record-range'", String.class,TENANT.key());
            db.update("update summer_permission_data_scope set data_resource_key=null,action=null where domain_key=? and permission_id=?",
                    TENANT.key(),scopePermission);
            db.update("insert into summer_permission_data_interface(domain_key,permission_id,interface_permission_id) values(?,?,?)",
                    TENANT.key(),scopePermission,installed);
            range("SELF");
            page(0,1,"2");
            mvc.perform(member(delete(URL + "/1").param("version","1"),WRITE))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.changed").value(false));
            mvc.perform(member(put(URL + "/1").contentType("application/json")
                    .content("{\"name\":\"forbidden\",\"version\":1}"),WRITE,PARAMETER))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.changed").value(false));
            range("DEPARTMENT");
            page(0,2,"2");
            page(1,2,"3");
            range("DEPARTMENT_AND_DESCENDANTS");
            page(0,4,"1");
            page(3,4,"4");
            db.update("insert into summer_permission_selected_department(domain_key,permission_id,department_id) values(?,?,?)",
                    TENANT.key(),scopePermission,"org-engineering");
            range("SPECIFIED_DEPARTMENTS");
            page(0,1,"4");
            mvc.perform(create("outside","desk")).andExpect(status().isForbidden());
            db.update("delete from summer_permission_selected_department where domain_key=? and permission_id=?",TENANT.key(),scopePermission);
            range("SELF");
            mvc.perform(keyed(null,"desk")).andExpect(status().isBadRequest());
            var created = mvc.perform(keyed("same-request","desk")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.owner").value(MEMBER))
                    .andExpect(jsonPath("$.data.department").value("org-acme")).andReturn().getResponse();
            String generated = mapper.readTree(created.getContentAsByteArray()).path("data").path("id").asString();
            mvc.perform(keyed("same-request","desk")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.id").value(generated));
            mvc.perform(keyed("same-request","another")).andExpect(status().isConflict());
            assertThat(business.queryForObject("select count(*) from cfg_asset where name='desk'",Integer.class)).isOne();
            String event = business.queryForObject("select event_id from cfg__summer_write where operation_id='create'",String.class);
            assertThat(db.queryForObject("select count(*) from summer_op_log where event_id=? and tenant_id=? and principal=? "
                    + "and action='PLUGIN_BUSINESS_WRITE' and result='SUCCESS' and resource='plugin-operation:plugin-data/create'",
                    Integer.class, event,TENANT.id(),MEMBER)).isOne();
            assertThat(db.queryForObject("select detail_json from summer_op_log where event_id=?",String.class,event))
                    .contains("2.0.0","create",installation).doesNotContain("same-request","desk");
            // Simulate losing the acknowledgement after the audit service has committed.
            business.update("update cfg__summer_write set delivered=0 where event_id=?",event);
            mvc.perform(get(BASE+"/plugin-data/diagnostic").with(actor("installer","platform.plugins.read")))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.businessAudit.pending").value(1));
            mvc.perform(commandRetry()).andExpect(status().isOk()).andExpect(jsonPath("$.data.pending").value(0));
            assertThat(db.queryForObject("select count(*) from summer_op_log where event_id=?", Integer.class,event)).isOne();
            mvc.perform(member(delete(URL + "/2").param("version","1"),WRITE))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.changed").value(true));
            assertThat(business.queryForObject("select count(*) from cfg_asset where tenant_id='ent-beta'",Integer.class)).isOne();
            db.update("delete from summer_permission_data_interface where domain_key=? and permission_id=?",TENANT.key(),scopePermission);
            mvc.perform(keyed("same-request","desk")).andExpect(status().isForbidden());
            mvc.perform(member(get(URL + "/list"), READ)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.total").value(0));
        }
    }

    private MockHttpServletRequestBuilder commandRetry() {
        return change(post(BASE + "/plugin-data:retry-audit"), 2);
    }

    private void range(String preset) {
        db.update("update summer_permission_data_scope set scope_preset=? where domain_key=? and permission_id=?",
                preset,TENANT.key(),scopePermission);
        db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?",TENANT.key());
    }

    private void page(int page, int count, String id) throws Exception {
        mvc.perform(member(get(URL + "/list").param("size","1").param("page", "" + page),READ))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(count))
                .andExpect(jsonPath("$.data.items.length()").value(1)).andExpect(jsonPath("$.data.items[0].id").value(id));
    }
}
