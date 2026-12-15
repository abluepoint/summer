package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.PlatformDirectoryInstallation;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionResourceAssociations;
import com.abluepoint.summer.sample.authorization.application.permission.MenuPublicationState;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.application.name=runtime-access-test")
@AutoConfigureMockMvc
@Import(CurrentManagedAuthorizationTestFixture.class)
class RuntimeAccessHttpTest {
    private static final String ADMIN = "summer-user";
    private static final String TENANT = "ent-acme";
    private static final String ROOT = "/api/v1/enterprises/" + TENANT;
    private static final String BASE = ROOT + "/runtime-connections";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired CurrentManagedAuthorizationTestFixture fixture;
    @Autowired JpaQueries queries;
    @Autowired ManagedInterfaceResources resources;
    @Autowired PermissionResourceAssociations associations;
    @Autowired MenuPublicationState publication;
    @Autowired PlatformTransactionManager transactions;
    @Autowired RuntimeAccess access;

    @Test
    void replacesGrantsAndResolvesCurrentActiveMembershipWithoutGivingManagementRights() throws Exception {
        db.execute("create table if not exists summer_platform_directory_install(id int primary key)");
        var installer = new PlatformDirectoryInstallation(queries, resources, associations, publication);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> installer.installEnterpriseManagement());
        String name = "runtime-member";
        fixture.activeUser(Domain.enterprise(TENANT), name);
        String member = db.queryForObject("select member_id from summer_enterprise_member where subject=? and enterprise_id=?",
                String.class, name, TENANT);
        mvc.perform(post(BASE).with(user(ADMIN)).with(csrf()).contentType("application/json")
                .content("{\"name\":\"test-runtime\",\"provider\":\"OTHER\"}")).andExpect(status().isCreated());
        String id = db.queryForObject("select runtime_id from summer_agent_runtime_connection where name='test-runtime'", String.class);
        String path = BASE + "/" + id + "/access";
        assertThat(access.authorized(TENANT, ADMIN)).isEmpty();
        mvc.perform(get(path).with(user(ADMIN))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(0));
        mvc.perform(get(path).with(user(name))).andExpect(status().isForbidden());
        mvc.perform(get(path.replace(TENANT, "other")).with(user(ADMIN))).andExpect(status().isForbidden());

        db.update("insert into summer_enterprise_user_group(id,enterprise_id,name,description) values ('g',?,'工程',''),('x','other','外部','')", TENANT);
        String both = """
                {"version":0,"members":[{"id":"%s"}],"groups":[{"id":"g"}]}
                """.formatted(member);
        String empty = "{\"version\":0,\"members\":[],\"groups\":[]}";
        for (String invalid : new String[] {both.replace("\"g\"", "\"x\""), both.replace(member, "no-such-user"),
                both.replace("\"g\"", "\"g\"},{\"id\":\"g\""), "{\"version\":0,\"groups\":[]}", empty.replace("[]", "null")})
            save(path, invalid, 400);
        save(path, both, 200);
        save(path, empty, 409);
        assertThat(access.authorized(TENANT, name)).containsExactly(UUID.fromString(id));
        assertThat(access.authorized("other", name)).isEmpty();
        assertThat(access.authorized(TENANT, ADMIN)).isEmpty();
        mvc.perform(put(path).with(user(name)).with(csrf()).contentType("application/json").content(both))
                .andExpect(status().isForbidden());
        mvc.perform(get(path).with(user(ADMIN))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.groups[0].selected").value(true))
                .andExpect(jsonPath("$.data.members[?(@.selected == true)].id", org.hamcrest.Matchers.contains(member)));
        save(path, "{\"version\":1,\"members\":[],\"groups\":[{\"id\":\"g\"}]}", 200);
        assertThat(access.authorized(TENANT, name)).isEmpty();
        db.update("insert into summer_enterprise_group_member(enterprise_id,group_id,member_id) values (?,'g',?)", TENANT, member);
        assertThat(access.authorized(TENANT, name)).containsExactly(UUID.fromString(id));
        db.update("update summer_enterprise_member set status='DISABLED' where member_id=?", member);
        assertThat(access.authorized(TENANT, name)).isEmpty();
        save(path, both.replace(":0", ":2"), 400);
        db.update("update summer_enterprise_member set status='ACTIVE' where member_id=?", member);
        db.update("update summer_auth_user set active=false where username=?", name);
        assertThat(access.authorized(TENANT, name)).isEmpty();
        db.update("update summer_auth_user set active=true where username=?", name);
        assertThat(access.authorized(TENANT, name)).containsExactly(UUID.fromString(id));
        db.update("delete from summer_enterprise_group_member where member_id=?", member);
        assertThat(access.authorized(TENANT, name)).isEmpty();
        save(path, both.replace(":0", ":2"), 200);
        save(path, empty.replace(":0", ":3"), 200);
        assertThat(access.authorized(TENANT, name)).isEmpty();
        save(path, both.replace(":0", ":4"), 200);
        mvc.perform(delete(BASE + "/" + id).with(user(ADMIN)).with(csrf())).andExpect(status().isOk());
        for (String suffix : new String[]{"member", "group"})
            assertThat(db.queryForObject("select count(*) from summer_agent_runtime_" + suffix + " where runtime_id=?", Integer.class, id)).isZero();
    }

    private void save(String path, String body, int expected) throws Exception {
        mvc.perform(put(path).with(user(ADMIN)).with(csrf()).contentType("application/json").content(body))
                .andExpect(status().is(expected));
    }
}
