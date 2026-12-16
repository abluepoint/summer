package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.sample.persistence.JpaQueries;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.abluepoint.summer.sample.authorization.application.permission.MenuPublicationState;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionResourceAssociations;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {"summer.sample.authorization.managed-bootstrap-domains=PLATFORM:platform",
        "spring.datasource.url=jdbc:h2:mem:enterprise-profile;MODE=MySQL;DB_CLOSE_DELAY=-1"})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@Import({RolePermissionHttpTest.Schema.class, ManagedDomainOnboardingHttpTest.InstallationSchema.class})
class EnterpriseInformationHttpTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired JpaQueries queries;
    @Autowired ObjectMapper json;
    @Autowired ManagedInterfaceResources resources;
    @Autowired PermissionResourceAssociations associations;
    @Autowired MenuPublicationState publication;
    @Autowired PlatformTransactionManager transactions;
    @Autowired com.abluepoint.summer.sample.authorization.application.permission.ManagedPermissionAccess access;
    @Autowired com.abluepoint.summer.sample.enterprise.EnterpriseRegistry enterprises;

    @org.junit.jupiter.api.BeforeEach
    void installEnterprisePage() {
        db.execute("create table if not exists summer_platform_directory_install(id int primary key)");
        var installer = new PlatformDirectoryInstallation(queries, resources, associations, publication);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> installer.installEnterpriseInformation());
    }

    @Test
    void enterpriseInformationOpensFromPlatformManagement() throws Exception {
        mvc.perform(get("/api/v1/platform/authorization/navigation").param("clientCode","web").with(user("summer-user")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[?(@.menuId == 'platform/enterprise-information')].parentMenuId",
                        org.hamcrest.Matchers.contains("platform-management")))
                .andExpect(jsonPath("$.data.items[?(@.menuId == 'platform/enterprise-information')].titleKey",
                        org.hamcrest.Matchers.contains("平台企业管理")))
                .andExpect(jsonPath("$.data.items[?(@.menuId == 'platform-management')].navOnly",
                        org.hamcrest.Matchers.contains(true)));
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void renamesOnlyThePublishedPlatformEntryOnce() {
        var installer = new PlatformDirectoryInstallation(queries, resources, associations, publication);
        db.update("delete from summer_platform_directory_install where id=10");
        db.update("update summer_menu_publication set published=true,manifest_version=28 where publication_id='global'");
        db.update("""
                insert into summer_menu_manifest_item(menu_id,parent_menu_id,path,title_key,icon_key,sort_order,manifest_version,client_code,created_at,updated_at)
                values ('platform/enterprise-information','platform-management','/platform/enterprise-information','企业信息管理','',50,28,'web',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP),
                       ('enterprise/information','enterprise-management','/enterprise/information','企业信息管理','',60,28,'web',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """);
        installer.installEnterpriseInformation();
        installer.installEnterpriseInformation();
        assertEquals(29, publication.read().manifestVersion());
        assertEquals(java.util.List.of("企业信息管理", "平台企业管理"), db.queryForList("""
                select title_key from summer_menu_manifest_item where menu_id in ('enterprise/information','platform/enterprise-information')
                and manifest_version=29 order by menu_id
                """, String.class));
    }

    @Test
    void areaPickerLoadsOnlyTheRequestedBranch() throws Exception {
        db.execute("create table if not exists summer_administrative_division(id varchar(36) primary key, name varchar(120), code varchar(9), parent_id varchar(36), area_level int)");
        db.update("""
                insert into summer_administrative_division(id,name,parent_id,area_level) values
                ('bj','北京市',null,1),('hd','海淀区','bj',3),('hb','河北省',null,1),
                ('sjz','石家庄市','hb',2),('ca','长安区','sjz',3)
                """);
        String path = "/api/v1/platform/enterprise-information/areas";
        var admin = user("summer-user");
        mvc.perform(get(path).with(user("no-access"))).andExpect(status().isForbidden());
        mvc.perform(get(path).with(admin)).andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2));
        mvc.perform(get(path).param("level","2").param("parentId","bj").with(admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].name").value("北京市"));
        mvc.perform(get(path).param("level","3").param("parentId","bj").with(admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].name").value("海淀区"));
        mvc.perform(get(path).param("level","2").param("parentId","hb").with(admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value("sjz"));
        mvc.perform(get(path).param("level","3").param("parentId","sjz").with(admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].name").value("长安区"));
    }

    @Test
    void profileSharesTheTenantLifecycleAndVersion() throws Exception {
        var admin = user("summer-user");
        String path = "/api/v1/platform/enterprise-information";
        mvc.perform(get(path).with(user("no-access"))).andExpect(status().isForbidden());
        mvc.perform(get(path).with(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.enterpriseId=='ent-acme')]").isNotEmpty());
        String input = """
                {"name":"登记测试企业","creditCode":"91110108551385082Q","province":"北京市","city":"北京市",
                 "district":"海淀区","registeredCapital":"147652.544100万人民币","establishedOn":"2010-03-03"}
                """;
        var result = mvc.perform(post(path).with(admin).with(csrf()).contentType("application/json").content(input))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.registration.district").value("海淀区")).andReturn();
        var row = json.readTree(result.getResponse().getContentAsByteArray()).path("data");
        String id = row.path("enterpriseId").asString();
        String tenantId = row.path("tenantId").asString();
        assertNotEquals(id, tenantId);
        assertEquals(1, db.queryForObject("select count(*) from summer_tenant_member where tenant_id=? and subject='summer-user'", Integer.class, tenantId));
        int total = db.queryForObject("select count(*) from summer_enterprise", Integer.class);
        mvc.perform(post(path).with(admin).with(csrf()).contentType("application/json").content(input)).andExpect(status().isConflict());
        assertEquals(total, db.queryForObject("select count(*) from summer_enterprise", Integer.class));
        var update = json.readTree(input).deepCopy();
        ((tools.jackson.databind.node.ObjectNode) update).put("version", row.path("version").asLong()).put("name", "更名企业");
        mvc.perform(put(path + "/" + id).with(admin).with(csrf()).contentType("application/json").content(update.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("更名企业"));
        mvc.perform(put(path + "/" + id).with(admin).with(csrf()).contentType("application/json").content(update.toString()))
                .andExpect(status().isConflict());
        assertEquals("更名企业", db.queryForObject("select name from summer_enterprise where enterprise_id=?", String.class, id));
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void upgradesExistingMaintenancePermissionOnlyOnce() {
        var routes = db.queryForList("""
                select resource_id from summer_interface_resource where active=true and
                ((normalized_path='/api/v1/platform/enterprise-information/{id}' and http_method='DELETE') or
                 (normalized_path='/api/v1/platform/enterprise-information/{id}/disable' and http_method='POST'))
                """, String.class);
        assertEquals(2, routes.size());
        String unbind = """
                delete from summer_permission_resource where domain_key='PLATFORM:platform'
                and permission_id='enterprise-information-manage' and resource_id=?
                """;
        for (String route : routes) assertEquals(1, db.update(unbind, route));
        db.update("delete from summer_platform_directory_install where id=6");
        var installer = new PlatformDirectoryInstallation(queries, resources, associations, publication);
        installer.installEnterpriseInformation();
        for (String route : routes) assertEquals(1, db.update(unbind, route));
        installer.installEnterpriseInformation();
        for (String route : routes) assertEquals(0, db.update(unbind, route));
    }

    @Test
    void tenantProfileUsesItsOwnRecordVersionAndSeparateReadAndEditGrants() throws Exception {
        var installer = new PlatformDirectoryInstallation(queries, resources, associations, publication);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> installer.installEnterpriseManagement());
        String platform = "/api/v1/platform/enterprise-information";
        String input = """
                {"name":"企业甲","creditCode":"91110108551385084Q","province":"北京市","city":"北京市","district":"海淀区"}
                """;
        var admin = user("summer-user");
        var result = mvc.perform(post(platform).with(admin).with(csrf()).contentType("application/json").content(input))
                .andExpect(status().isOk()).andReturn();
        var row = json.readTree(result.getResponse().getContentAsByteArray()).path("data");
        String id = row.path("enterpriseId").asString();
        String tenantId = row.path("tenantId").asString();
        assertNotEquals(id, tenantId);
        String path = "/api/v1/enterprises/" + tenantId + "/information";
        long version = row.path("version").asLong();
        var other = mvc.perform(post(platform).with(admin).with(csrf()).contentType("application/json")
                .content(input.replace("企业甲", "企业乙").replace("85084Q", "85085Q")))
                .andExpect(status().isOk()).andReturn();
        String otherId = json.readTree(other.getResponse().getContentAsByteArray()).at("/data/tenantId").asString();
        mvc.perform(get(path).with(admin)).andExpect(status().isOk()).andExpect(jsonPath("$.data.enterpriseId").value(id));
        String edit = input.replace("企业甲", "已修改的企业甲").replace("{", "{\"version\":" + version + ",");
        mvc.perform(put(path).with(admin).with(csrf()).contentType("application/json").content(edit))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("已修改的企业甲"));
        mvc.perform(put(path).with(admin).with(csrf()).contentType("application/json").content(edit))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/v1/enterprises/" + otherId + "/information").with(admin))
                .andExpect(jsonPath("$.data.name").value("企业乙"));
        assertEquals(1, db.update("delete from summer_role_platform_permission where domain_key=? and permission_id='tenant-information-edit'", "TENANT:" + tenantId));
        mvc.perform(get(path).with(admin)).andExpect(status().isOk());
        mvc.perform(put(path).with(admin).with(csrf()).contentType("application/json").content(edit))
                .andExpect(status().isForbidden());
        db.update("update summer_tenant_member set status='DISABLED' where tenant_id=? and subject=?", otherId, "summer-user");
        mvc.perform(get("/api/v1/enterprises/" + otherId + "/information").with(admin)).andExpect(status().isForbidden());
    }

    @Test
    void disableAndDeleteRevokeTenantAccessAndReleaseTheRegistration() throws Exception {
        var admin = user("summer-user");
        String path = "/api/v1/platform/enterprise-information";
        String input = """
                {"name":"生命周期企业","creditCode":"91110108551385083Q","province":"北京市","city":"北京市","district":"海淀区"}
                """;
        var created = mvc.perform(post(path).with(admin).with(csrf()).contentType("application/json").content(input))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ACTIVE")).andReturn();
        var row = json.readTree(created.getResponse().getContentAsByteArray()).path("data");
        String id = row.path("enterpriseId").asString();
        String tenantId = row.path("tenantId").asString();
        assertNotEquals(id, tenantId);
        String version = row.path("version").asString();
        String item = path + "/" + id;
        var domain = com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.tenant(tenantId);
        var actor = new org.springframework.security.authentication.TestingAuthenticationToken("summer-user", null, "USER");
        assertTrue(access.active(domain, actor));
        mvc.perform(post(item+"/disable").param("version",version).with(user("no-access")).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(delete(item).param("version",version).with(user("no-access")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete(item).with(admin).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(post(item+"/disable").param("version","bad").with(admin).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(post(item+"/disable").param("version","999").with(admin).with(csrf())).andExpect(status().isConflict());
        var disabled = mvc.perform(post(item+"/disable").param("version",version).with(admin).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("DISABLED")).andReturn();
        String next = json.readTree(disabled.getResponse().getContentAsByteArray()).at("/data/version").asString();
        assertFalse(access.active(domain, actor));
        assertFalse(enterprises.exists(tenantId));
        mvc.perform(get(path).with(admin)).andExpect(jsonPath("$.data[?(@.enterpriseId=='"+id+"' && @.status=='DISABLED')]").isNotEmpty());
        mvc.perform(post(path).with(admin).with(csrf()).contentType("application/json").content(input)).andExpect(status().isConflict());
        mvc.perform(delete(item).param("version",version).with(admin).with(csrf())).andExpect(status().isConflict());
        mvc.perform(delete(item).param("version",next).with(admin).with(csrf())).andExpect(status().isOk());
        mvc.perform(delete(item).param("version",next).with(admin).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(post(item+"/disable").param("version",next).with(admin).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(get(path).with(admin)).andExpect(jsonPath("$.data[?(@.enterpriseId=='"+id+"')]").isEmpty());
        assertFalse(access.active(domain, actor));
        assertEquals(1, db.queryForObject("select count(*) from summer_tenant_member where tenant_id=?", Integer.class,tenantId));
        assertEquals(3, db.queryForObject("select count(*) from summer_directory_journal where tenant_id=? and namespace='platform.enterprise.audit'", Integer.class,tenantId));
        var archived = db.queryForObject("select payload from summer_directory_journal where tenant_id=? and namespace='platform.enterprise.registration.archive'", String.class,tenantId);
        assertEquals("91110108551385083Q", json.readTree(archived).path("creditCode").asString());
        var replacement = mvc.perform(post(path).with(admin).with(csrf()).contentType("application/json").content(input))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ACTIVE")).andReturn();
        assertNotEquals(id, json.readTree(replacement.getResponse().getContentAsByteArray()).at("/data/enterpriseId").asString());
    }
}
