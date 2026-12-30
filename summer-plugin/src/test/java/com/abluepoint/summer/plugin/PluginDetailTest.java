package com.abluepoint.summer.plugin;

import com.abluepoint.summer.plugin.api.PluginSnapshot;
import org.junit.jupiter.api.Test;
import java.util.*;

import static org.assertj.core.api.Assertions.*;

class PluginDetailTest {
    private static final String DOCUMENT = """
            {"pluginId":"ledger","backend":"spring-mvc","domain":"TENANT","extensions":{
              "summer.http.endpoint@1":[
                {"id":"list","method":"GET","path":"/assets/list"},
                {"id":"detail","method":"GET","path":"/assets/{id}/detail",
                 "fields":[{"param":"id","style":"pluginRecordId","source":"PATH"}]}],
              "summer.data.resource@2":[{"id":"asset","primaryKey":"id",
                "scope":{"owner":"owner_id","department":"department_id"},
                "columns":[{"name":"id","type":"VARCHAR(64)"},{"name":"name","type":"VARCHAR(120)"},
                  {"name":"version","type":"BIGINT"},{"name":"owner_id","type":"VARCHAR(128)"},
                  {"name":"department_id","type":"VARCHAR(64)"}],"read":["list","detail"]}],
              "summer.cache.detail@1":[{"id":"detail","resource":"asset","version":"version","columns":["id","name","version"]}]
            }}
            """;

    private PluginSnapshot snapshot(String doc) {
        return new PluginSnapshot("ledger","Ledger","TENANT",doc,Set.of("detail","list"),Map.of(),Map.of());
    }

    @Test void onlyOneExplicitVersionedProjectionIsEligible() {
        var snapshot = snapshot(DOCUMENT);
        assertThat(snapshot.details()).containsOnlyKeys("detail");
        assertThat(snapshot.details().get("detail").columns()).containsExactly("id","name","version");
        assertThat(snapshot.trackedResources()).containsExactly("asset");
        assertThat(snapshot("{}").details()).isEmpty();
        assertThat(snapshot("{}").trackedResources()).isEmpty();
    }

    @Test void declarationsCannotSelectListsUnknownFieldsOrHostCacheKeys() {
        for (var candidate : List.of(
                DOCUMENT.replace("\"detail\",\"resource\"", "\"list\",\"resource\""),
                DOCUMENT.replace("\"name\",\"version\"", "\"unknown\",\"version\""),
                DOCUMENT.replace("\"version\":\"version\"", "\"version\":\"name\""),
                DOCUMENT.replace("\"list\",\"detail\"", "\"list\""),
                DOCUMENT.replace("\"GET\",\"path\":\"/assets/{id}", "\"POST\",\"path\":\"/assets/{id}"),
                DOCUMENT.replace("\"resource\":\"asset\"", "\"resource\":\"asset\",\"tenant\":\"injected\""),
                DOCUMENT.replace("\"id\",\"name\",\"version\"", "\"id\",\"id\",\"version\""),
                DOCUMENT.replace("\"source\":\"PATH\"", "\"source\":\"PARAM\""))) {
            assertThatThrownBy(() -> snapshot(candidate).details()).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
