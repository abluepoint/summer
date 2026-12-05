package com.abluepoint.summer.sample.identity;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PersonalSecurityHttpTest extends IdentityHttpSupport {
    private static final String CONTACTS = "/api/v1/profile/security-contacts";
    @Autowired AuthUserService localUsers;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;

    @Test void personalGenderAndBirthdayAreOptionalAndSurviveLegacyProfileUpdates() throws Exception {
        identityFacts();
        String username = "profile-owner-" + UUID.randomUUID();
        String password = UUID.randomUUID().toString();
        localUsers.create(username, password);
        String token = "Bearer " + login(username, password);
        String endpoint = "/api/v1/profile";
        var body = json.createObjectNode().put("nickname", "昵称").putNull("region").putNull("location")
                .putNull("address").put("bio", "个人简介");
        var updated = body.deepCopy()
                .put("gender", "FEMALE").put("birthday", "2000-02-29");

        mvc.perform(put(endpoint).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(updated.toString())).andExpect(status().isOk());
        mvc.perform(put(endpoint).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(body.toString())).andExpect(status().isOk());
        var managed = localUsers.saveManagedProfile(username, new PersonalDetails("管理端昵称", null, null, null, "个人简介"));
        var managedDetails = json.valueToTree(managed).path("details");
        assertThat(managedDetails.has("gender")).isFalse();
        assertThat(managedDetails.has("birthday")).isFalse();
        mvc.perform(get(endpoint).header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.details.nickname").value("管理端昵称"))
                .andExpect(jsonPath("$.data.details.gender").value("FEMALE"))
                .andExpect(jsonPath("$.data.details.birthday").value("2000-02-29"));
        for (var invalid : java.util.List.of(updated.deepCopy().put("gender", "unexpected"),
                updated.deepCopy().put("birthday", "2001-02-29"), updated.deepCopy().put("birthday", "9999-01-01"))) {
            mvc.perform(put(endpoint).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                    .content(invalid.toString())).andExpect(status().isBadRequest());
        }

        var cleared = updated.putNull("gender").putNull("birthday");
        mvc.perform(put(endpoint).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(cleared.toString())).andExpect(status().isOk());
        mvc.perform(get(endpoint).header("Authorization", token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.details.gender").isEmpty())
                .andExpect(jsonPath("$.data.details.birthday").isEmpty())
                .andExpect(jsonPath("$.data.details.bio").value("个人简介"));
    }

    @Test void localUserCanSelectAndSaveAnAdministrativeArea() throws Exception {
        identityFacts();
        String username = "area-owner-" + UUID.randomUUID();
        String password = UUID.randomUUID().toString();
        localUsers.create(username, password);
        String token = "Bearer " + login(username, password);
        String endpoint = "/api/v1/profile/areas";
        db.execute("""
                create table if not exists summer_administrative_division(
                    id varchar(36) primary key, name varchar(120), code varchar(9),
                    parent_id varchar(36), area_level int)
                """);
        String province = UUID.randomUUID().toString();
        String city = UUID.randomUUID().toString();
        String district = UUID.randomUUID().toString();
        db.update("insert into summer_administrative_division values (?, ?, ?, ?, ?)",
                province, "广东省", "440000", null, 1);
        db.update("insert into summer_administrative_division values (?, ?, ?, ?, ?)",
                city, "深圳市", "440300", province, 2);
        db.update("insert into summer_administrative_division values (?, ?, ?, ?, ?)",
                district, "南山区", "440305", city, 3);

        mvc.perform(get(endpoint)).andExpect(status().isUnauthorized());
        mvc.perform(get(endpoint).header("Authorization", token).param("level", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[?(@.id == '%s')].name", province).value("广东省"));
        mvc.perform(get(endpoint).header("Authorization", token).param("level", "2").param("parentId", province))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(city));
        mvc.perform(get(endpoint).header("Authorization", token).param("level", "3").param("parentId", city))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(district));
        mvc.perform(get(endpoint).header("Authorization", token).param("level", "2"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(endpoint).header("Authorization", token).param("level", "4"))
                .andExpect(status().isBadRequest());

        String location = "广东省 / 深圳市 / 南山区";
        mvc.perform(put("/api/v1/profile").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new PersonalDetails(null, "中国", location, null, null))))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/profile").header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.details.region").value("中国"))
                .andExpect(jsonPath("$.data.details.location").value(location));
    }

    @Test void passwordChangeRequiresTheCurrentPasswordAndInvalidatesOnlyTheOwnersCredentials() throws Exception {
        identityFacts();
        String username = "personal-" + UUID.randomUUID();
        String otherUser = "other-" + UUID.randomUUID();
        String current = UUID.randomUUID().toString();
        String replacement = UUID.randomUUID().toString();
        localUsers.create(username, current);
        localUsers.create(otherUser, current);
        String first = login(username, current);
        String second = login(username, current);
        String other = login(otherUser, current);

        mvc.perform(post("/api/v1/profile/password").contentType(MediaType.APPLICATION_JSON)
                .content(passwords(current, replacement))).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/profile/password").header("Authorization", "Bearer " + first)
                .contentType(MediaType.APPLICATION_JSON).content(passwords(replacement, current)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/profile/password").header("Authorization", "Bearer " + first)
                .contentType(MediaType.APPLICATION_JSON).content(passwords(current, replacement)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.changed").value(true));
        for (String expired : new String[]{first, second}) {
            mvc.perform(get("/api/v1/profile").header("Authorization", "Bearer " + expired))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(get("/api/v1/profile").header("Authorization", "Bearer " + other))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.username").value(otherUser));
        mvc.perform(get("/api/v1/profile").header("Authorization", "Bearer " + login(username, replacement)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.username").value(username));
    }

    private String passwords(String current, String replacement) {
        return json.writeValueAsString(Map.of("currentPassword", current, "newPassword", replacement));
    }

    @Test void securityContactsArePrivateAndOnlyUpdatedWithTheCurrentPassword() throws Exception {
        identityFacts();
        String owner = "contact-owner-" + UUID.randomUUID();
        String other = "contact-other-" + UUID.randomUUID();
        String password = UUID.randomUUID().toString();
        localUsers.create(owner, password);
        localUsers.create(other, password);
        String ownerToken = "Bearer " + login(owner, password);
        String otherToken = "Bearer " + login(other, password);

        mvc.perform(get(CONTACTS)).andExpect(status().isUnauthorized());
        mvc.perform(get(CONTACTS).header("Authorization", ownerToken))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.securityPhone").isEmpty())
                .andExpect(jsonPath("$.data.securityEmail").isEmpty());
        mvc.perform(put(CONTACTS + "/phone").header("Authorization", ownerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(contact("securityPhone", "ABC", password)))
                .andExpect(status().isBadRequest());
        mvc.perform(put(CONTACTS + "/phone").header("Authorization", ownerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(contact("securityPhone", "+12025550100", "incorrect")))
                .andExpect(status().isBadRequest());
        mvc.perform(get(CONTACTS).header("Authorization", ownerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.securityPhone").isEmpty());
        mvc.perform(put(CONTACTS + "/phone").header("Authorization", ownerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(contact("securityPhone", "+12025550100", password)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.securityPhone").value("+12025550100"));
        mvc.perform(put(CONTACTS + "/email").header("Authorization", ownerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(contact("securityEmail", "bad-email", password)))
                .andExpect(status().isBadRequest());
        mvc.perform(put(CONTACTS + "/email").header("Authorization", ownerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(contact("securityEmail", "recovery@example.test", password)))
                .andExpect(status().isBadRequest());
        localUsers.saveManagedContacts(owner,
                new AuthUserService.SecurityContacts("+12025550100", "recovery@example.test", true));
        mvc.perform(get(CONTACTS).header("Authorization", ownerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.securityEmailVerified").value(false));
        mvc.perform(get(CONTACTS).header("Authorization", otherToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.securityPhone").isEmpty())
                .andExpect(jsonPath("$.data.securityEmail").isEmpty());
        mvc.perform(put(CONTACTS + "/phone").header("Authorization", ownerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(contact("securityPhone", null, password))).andExpect(status().isOk());
        mvc.perform(get(CONTACTS).header("Authorization", ownerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.securityPhone").isEmpty())
                .andExpect(jsonPath("$.data.securityEmail").value("recovery@example.test"));
        mvc.perform(put("/api/v1/profile").header("Authorization", ownerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new PersonalDetails("个人昵称", null, null, null, null))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.details.nickname").value("个人昵称"))
                .andExpect(jsonPath("$.data.details.email").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.details.securityEmail").doesNotHaveJsonPath());
        mvc.perform(get(CONTACTS).header("Authorization", ownerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.securityEmail").value("recovery@example.test"));
    }

    private String contact(String field, String value, String password) {
        return json.createObjectNode().put("currentPassword", password).put(field, value).toString();
    }
}
