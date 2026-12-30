package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.cache.SummerCacheManager;
import com.abluepoint.summer.sample.storage.FileStoreManager;
import com.abluepoint.summer.sample.storage.PluginFileStore;
import com.abluepoint.summer.sample.authorization.BusinessManagedAuthorizationTestFixture;
import com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture;
import com.abluepoint.summer.sample.organization.OrganizationMembershipProvisioner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;
import java.nio.file.Path;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:pluginDetails;MODE=MySQL;DB_CLOSE_DELAY=0",
        "summer.plugin.enabled=true"})
@AutoConfigureMockMvc
@Import({CurrentManagedAuthorizationTestFixture.class, PluginScopedHttpTest.TestPool.class})
@DirtiesContext
class PluginDetailHttpTest extends LedgerHttpFixture {
    @TempDir static Path store;
    static Bundle bundle;
    @Autowired OrganizationMembershipProvisioner departments;
    @Autowired JsonMapper json;
    @Autowired SummerCacheManager cache;
    @Autowired PluginFileStore attachments;
    @Autowired FileStoreManager repositories;
    @DynamicPropertySource static void configuration(DynamicPropertyRegistry props) throws Exception {
        props.add("summer.storage.root", () -> store.resolve("files").toString());
        bundle = fixture(props,store,"extended","2.1.0");
    }

    @Test void detailHasAnIndependentGrantAndAlwaysChecksTheSeparateBusinessDatabase() throws Exception {
        install(bundle,"ledgerPool");
        mvc.perform(get(BASE + "/plugin-data/diagnostic").with(actor("installer","platform.plugins.read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.details[0].operation").value("detail"))
                .andExpect(jsonPath("$.data.details[0].fileCategories[0]").value("asset-document"))
                .andExpect(jsonPath("$.data.details[0].columns[1]").value("name"));
        var crud = grants.grantInstalled(TENANT,MEMBER,op -> op.source().equals("OSGI")
                && !op.path().endsWith("/detail") && !op.path().contains("/attachments"));
        String memberId = db.queryForObject("select member_id from summer_tenant_member where tenant_id=? and subject=?",
                String.class,TENANT.id(),MEMBER);
        departments.assign(TENANT.id(),memberId,"org-acme");
        try (var data = new BusinessManagedAuthorizationTestFixture(db,transactions,resources)) {
            data.configuration(TENANT.id(),"dictionaries",false,"operator");
            data.configuration(TENANT.id(),"system-parameters",false,"operator");
            createConfiguration();
            var original = grantReads();
            // Published values use the original configuration interfaces, even inside a tenant plugin request.
            data.data(TENANT.id(),MEMBER,"dictionaries","read","TENANT_ALL");
            String platform = "PLATFORM:platform";
            String configRange = db.queryForObject("select permission_id from summer_permission_data_scope where domain_key=? "
                    + "and data_resource_key='dictionaries' and permission_id in (select permission_id from summer_role_permission "
                    + "where role_id in (select role_id from summer_permission_user_role where username=? and domain_key=?))",
                    String.class,platform,MEMBER,platform);
            db.update("update summer_permission_data_scope set data_resource_key=null,action=null where domain_key=? and permission_id=?",
                    platform,configRange);
            mvc.perform(settings()).andExpect(status().isForbidden());
            db.update("insert into summer_permission_data_interface(domain_key,permission_id,interface_permission_id) values(?,?,?)",
                    platform,configRange,original);
            // The fixture publishes the public dictionary under its own interface permission.
            // A link to the parameter permission must never cover this separate source.
            mvc.perform(settings()).andExpect(status().isForbidden());
            String dictionary = db.queryForObject("""
                    select distinct b.permission_id from summer_permission_resource b
                    join summer_interface_resource i on i.resource_id=b.resource_id
                    where b.domain_key=? and i.http_method='GET' and i.active=true
                      and i.normalized_path='/public/dictionaries/{code}'
                    """,String.class,platform);
            assertThat(dictionary).isNotEqualTo(original);
            db.update("insert into summer_permission_data_interface(domain_key,permission_id,interface_permission_id) values(?,?,?)",
                    platform,configRange,dictionary);
            db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?",platform);
            verifySettings(12,1);
            var scopes = java.util.List.of(READ, DICTIONARY, PARAMETER);
            var delegated = org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                    .jwt(j -> j.subject(MEMBER).claim("scope",String.join(" ",scopes)))
                    .authorities(scopes.stream().map(scope -> new org.springframework.security.core.authority.SimpleGrantedAuthority(
                            "SCOPE_"+scope)).toArray(org.springframework.security.core.GrantedAuthority[]::new));
            mvc.perform(get(URL+"/settings").with(delegated).header("X-Plugin-Install-Id",installation)
                    .header("X-Plugin-Revision","2")).andExpect(status().isOk());
            var restricted = org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                    .jwt(j -> j.subject(MEMBER).claim("scope",String.join(" ",scopes))
                            .claim("enterprise_memberships",java.util.List.of(java.util.Map.of(
                                    "enterpriseId","ent-beta","status","ACTIVE"))));
            mvc.perform(get(URL+"/settings").with(restricted).header("X-Plugin-Install-Id",installation)
                    .header("X-Plugin-Revision","2")).andExpect(status().isForbidden());
            data.data(TENANT.id(),MEMBER,"trial","read","SELF");
            String range = db.queryForObject("select permission_id from summer_permission_data_scope where domain_key=? "
                    + "and data_resource_key='trial'",String.class,TENANT.key());
            db.update("update summer_permission_data_scope set data_resource_key=null,action=null where domain_key=? and permission_id=?",
                    TENANT.key(),range);
            link(range,crud);
            var created = mvc.perform(create("desk","desk").header("Idempotency-Key",UUID.randomUUID()))
                    .andExpect(status().isOk()).andReturn().getResponse();
            String id = json.readTree(created.getContentAsByteArray()).path("data").path("id").asString();
            String path = URL + "/" + id + "/detail";
            mvc.perform(member(get(path),READ)).andExpect(status().isForbidden());
            String grant = grants.grantInstalled(TENANT,MEMBER,op -> op.source().equals("OSGI") && op.path().endsWith("/detail"));
            mvc.perform(member(get(path),READ)).andExpect(status().isForbidden());
            link(range,grant);
            var token = actor(MEMBER,READ);
            var request = get(path).header("X-Plugin-Install-Id",installation).header("X-Plugin-Revision","2").with(token);
            mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("desk"))
                    .andExpect(jsonPath("$.data._summer_instance").doesNotExist());
            var hits = cache.statistics().localHits();
            mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(1));
            assertThat(cache.statistics().localHits()).isGreaterThan(hits);
            mvc.perform(member(put(URL+"/"+id).contentType("application/json").content("{\"name\":\"changed\",\"version\":1}"),
                    WRITE,PARAMETER).header("Idempotency-Key", UUID.randomUUID())).andExpect(status().isOk());
            mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("changed"));
            verifyFiles(range,id);
            db.update("delete from summer_permission_data_interface where permission_id=? and interface_permission_id=?",range,grant);
            db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?",TENANT.key());
            mvc.perform(request).andExpect(status().isForbidden());
            link(range,grant);
            grants.revoke(TENANT,MEMBER,grant);
            mvc.perform(request).andExpect(status().isForbidden());
            mvc.perform(member(get(URL+"/list"),READ)).andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1));
            mvc.perform(change(post(BASE+"/plugin-data:disable"),2)).andExpect(status().isOk());
            mvc.perform(member(get(URL+"/list"),READ)).andExpect(status().isForbidden());
            mvc.perform(change(post(BASE+"/plugin-data:enable"),3)).andExpect(status().isOk());
            mvc.perform(member(get(URL+"/list"),READ)).andExpect(status().isForbidden());
        }
    }

    private void verifyFiles(String range, String id) throws Exception {
        String base = URL+"/"+id+"/attachments";
        String uploadUrl = base+"/upload";
        String body = "{\"name\":\"sample.txt\",\"content\":\"ZGVtby1vbmx5\"}";
        var upload = member(post(uploadUrl).contentType("application/json").content(body),WRITE)
                .header("Idempotency-Key","test-upload");
        mvc.perform(upload).andExpect(status().isForbidden());
        var grant = grants.grantInstalled(TENANT,MEMBER,op -> op.source().equals("OSGI")
                && op.path().endsWith("/attachments/upload"));
        link(range,grant);
        mvc.perform(upload).andExpect(status().isForbidden());
        var repo = repositories.register("synthetic files",FileStoreManager.Type.LOCAL,"synthetic");
        attachments.save(new PluginFileStore.Policy("plugin-data","asset-document",repo.id(),"",5,1,0));
        mvc.perform(member(post(uploadUrl).contentType("application/json").content(body),READ)
                .header("Idempotency-Key","test-upload")).andExpect(status().isForbidden());
        mvc.perform(member(post(uploadUrl).contentType("application/json").content(body.replace("ZGVtby1vbmx5","!")),WRITE)
                .header("Idempotency-Key","bad")).andExpect(status().isBadRequest());
        var uploaded = mvc.perform(upload).andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("sample.txt"))
                .andExpect(jsonPath("$.data.repositoryId").doesNotExist()).andExpect(jsonPath("$.data.content").doesNotExist())
                .andReturn().getResponse();
        String ref = json.readTree(uploaded.getContentAsByteArray()).path("data").path("id").asString();
        mvc.perform(upload).andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(ref));
        var attach = member(post(base+"/"+ref+"/link"),WRITE);
        mvc.perform(attach).andExpect(status().isForbidden());
        link(range,grants.grantInstalled(TENANT,MEMBER,op -> op.source().equals("OSGI") && op.path().endsWith("/link")));
        mvc.perform(attach).andExpect(status().isOk());
        mvc.perform(member(get(base),READ)).andExpect(status().isForbidden());
        link(range,grants.grantInstalled(TENANT,MEMBER,op -> op.source().equals("OSGI") && op.path().endsWith("/attachments")));
        mvc.perform(member(get(base),READ)).andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(ref));
        var download=member(get(base+"/"+ref),READ);
        mvc.perform(download).andExpect(status().isForbidden());
        String read=grants.grantInstalled(TENANT,MEMBER,op -> op.source().equals("OSGI")
                && op.method().equals("GET") && op.path().endsWith("/attachments/{reference}"));
        link(range,read);
        mvc.perform(download).andExpect(status().isOk()).andExpect(jsonPath("$.data.content").value("ZGVtby1vbmx5"))
                .andExpect(jsonPath("$.data.key").doesNotExist());
        grants.revoke(TENANT,MEMBER,read);
        mvc.perform(download).andExpect(status().isForbidden());
        var erase=member(delete(base+"/"+ref),WRITE);
        mvc.perform(erase).andExpect(status().isForbidden());
        link(range,grants.grantInstalled(TENANT,MEMBER,op -> op.source().equals("OSGI")
                && op.method().equals("DELETE") && op.path().endsWith("/attachments/{reference}")));
        mvc.perform(erase).andExpect(status().isOk());
        mvc.perform(erase).andExpect(status().isOk());
        mvc.perform(member(get(base),READ)).andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        assertThat(store.resolve("files/synthetic")).isEmptyDirectory();
    }

    private void link(String range, String operation) {
        db.update("insert into summer_permission_data_interface(domain_key,permission_id,interface_permission_id) values(?,?,?)",
                TENANT.key(),range,operation);
        db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?",TENANT.key());
    }
}
