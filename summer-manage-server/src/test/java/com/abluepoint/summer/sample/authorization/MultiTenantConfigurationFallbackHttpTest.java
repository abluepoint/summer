package com.abluepoint.summer.sample.authorization;

import com.abluepoint.summer.sample.cache.VersionedTwoLevelCache;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static com.abluepoint.summer.sample.authorization.MultiTenantConfigurationHttpTest.member;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:multi-config-fallback;MODE=MySQL;DB_CLOSE_DELAY=-1","summer.security.storage.keys=memory","summer.sample.resilience.enabled=true","summer.sample.resilience.timeout=5s","summer.sample.resilience.max-attempts=1"})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
class MultiTenantConfigurationFallbackHttpTest {
    @Autowired MockMvc mvc; @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean VersionedTwoLevelCache cache;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @Autowired com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources interfaces;
    private BusinessManagedAuthorizationTestFixture managed;
    @org.junit.jupiter.api.BeforeEach void prepareCurrentBusinessFixture() {
        managed = new BusinessManagedAuthorizationTestFixture(jdbc, transactions, interfaces);
    }
    @org.junit.jupiter.api.AfterEach void releaseCurrentBusinessFixture() { managed.close(); }
    @Test void parameterFallbackUsesThePlatformKeyVersionAndCurrentReadGrant() throws Exception {
        policy("ent-alpha", "system-parameters");
        String base = "/api/v1/platform/system-parameters";
        for (String key : List.of("cache.first", "cache.second")) {
            mvc.perform(post(base).with(member("cache-user")).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"key\":\"" + key + "\",\"type\":\"STRING\",\"value\":\"" + key + "\"}"))
                    .andExpect(status().isCreated());
            mvc.perform(get(base + "/" + key).with(member("cache-user")))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.value").value(key));
        }
        failCache();
        for (String key : List.of("cache.first", "cache.second"))
            mvc.perform(get(base + "/" + key).with(member("cache-user")))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.value").value(key));
        org.junit.jupiter.api.Assertions.assertEquals(1, jdbc.update(
                "update summer_system_parameter set version=version+1 where tenant_id='platform' and parameter_key='cache.first'"));
        mvc.perform(get(base + "/cache.first").with(member("cache-user"))).andExpect(status().isServiceUnavailable());
        mvc.perform(get(base + "/cache.second").with(member("cache-user")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.value").value("cache.second"));
        managed.revokeInterfaces("PLATFORM:platform", "cache-user");
        mvc.perform(get(base + "/cache.second").with(member("cache-user"))).andExpect(status().isForbidden());
    }
    @Test void withdrawingThePlatformDictionaryInvalidatesFallbackForEveryPublicAlias() throws Exception {
        policy("ent-alpha", "dictionaries");
        String path = "/api/v1/platform/dictionaries";
        mvc.perform(post(path).with(member()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"cache-dict\",\"name\":\"Cache\",\"publicReadable\":true}")).andExpect(status().isOk());
        String items = path + "/cache-dict/items";
        mvc.perform(post(items).with(member()).contentType(MediaType.APPLICATION_JSON)
                .content(com.abluepoint.summer.sample.dictionary.DraftRevisionFixture.revised(mvc, items,
                        "{\"value\":\"same-value\",\"label\":\"Global\",\"sortOrder\":1}"))).andExpect(status().isOk());
        String publish = path + "/cache-dict/publish";
        mvc.perform(post(publish).with(member()).contentType(MediaType.APPLICATION_JSON)
                .content(com.abluepoint.summer.sample.dictionary.DraftRevisionFixture.lifecycle(mvc, publish,
                        "{\"expectedVersion\":0}"))).andExpect(status().isOk());
        for (String tenant : List.of("ent-alpha", "ent-beta"))
            mvc.perform(get(publicDictionary(tenant)).with(member())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items[0].label").value("Global"));
        failCache();
        for (String tenant : List.of("ent-alpha", "ent-beta"))
            mvc.perform(get(publicDictionary(tenant)).with(member())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items[0].label").value("Global"));
        org.junit.jupiter.api.Assertions.assertEquals(1, jdbc.update(
                "update summer_dictionary_type set published=false where tenant_id='platform' and code='cache-dict'"));
        for (String tenant : List.of("ent-alpha", "ent-beta"))
            mvc.perform(get(publicDictionary(tenant)).with(member())).andExpect(status().isNotFound());
    }
    private void policy(String tenant, String resource) {
        managed.configuration(tenant, resource, true, "same-user", "cache-user", "operator");
    }
    private void failCache() { doThrow(new IllegalStateException("simulated dependency outage")).when(cache).get(anyString(),anyString(),anyString(),any(),any()); }
    private static String publicDictionary(String tenant) { return "/public/enterprises/"+tenant+"/dictionaries/cache-dict"; }
}
