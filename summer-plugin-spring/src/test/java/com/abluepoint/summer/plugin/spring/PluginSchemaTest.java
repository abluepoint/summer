package com.abluepoint.summer.plugin.spring;

import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase;
import com.abluepoint.summer.plugin.spring.api.PluginSchema;
import com.abluepoint.summer.plugin.spring.internal.data.PluginDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.*;

import static com.abluepoint.summer.plugin.spring.api.PluginDatabase.Mode.*;
import static org.assertj.core.api.Assertions.*;

class PluginSchemaTest {
    private static final String INITIAL = """
            {"backend":"spring-mvc","extensions":{
              "summer.http.endpoint@1":[{"id":"list","method":"GET"},{"id":"save","method":"POST"}],
              "summer.data.resource@1":[{"id":"asset","primaryKey":"id","read":["list"],"write":["save"],
                "columns":[{"name":"id","type":"BIGINT"},{"name":"name","type":"VARCHAR(100)"}]}]}}
            """;
    private final DriverManagerDataSource pool = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
    private final JdbcTemplate jdbc = new JdbcTemplate(pool);
    private final PluginSnapshot original = snapshot(INITIAL);
    private final PluginSnapshot extended = snapshot(INITIAL.replace("resource@1", "resource@2")
            .replace("\"VARCHAR(100)\"}", """
                    "VARCHAR(100)"},{"name":"category","type":"VARCHAR(40)","nullable":true,"backfill":"unclassified"}
                    """));

    private static PluginSnapshot snapshot(String json) {
        return new PluginSnapshot("ledger", "Ledger", "TENANT", json, Set.of("list","save"), Map.of(), Map.of());
    }

    @Test void readOnlyPlanGuardsAgainstDriftAndRetriesAnInterruptedBackfillInBothNamespaces() {
        for (var ns : List.of(new PluginDatabase.Namespace(TABLE_PREFIX, "ledger_", null, true),
                new PluginDatabase.Namespace(SCHEMA, null, "ledger_db", true))) {
            var db = new PluginDatabase(pool, pool, ns);
            new PluginDataSource(db, original);
            var table = ns.mode() == TABLE_PREFIX ? "ledger_asset" : "ledger_db.asset";
            jdbc.update("insert into " + table + "(tenant_id,id,name) values('a',1,'old')");
            var plan = PluginSchema.inspect(db, original, extended);
            assertThat(plan.executable()).isTrue();
            assertThat(plan.steps()).extracting(PluginSchema.Step::kind).containsExactly("ADD_COLUMN", "BACKFILL");
            assertThat(plan.steps().getFirst().table().toLowerCase()).endsWith(table);
            assertThat(plan.steps().getLast().rows()).isOne();
            assertThatThrownBy(() -> jdbc.queryForList("select category from " + table))
                    .isInstanceOf(org.springframework.jdbc.BadSqlGrammarException.class);
            // A crash after a committed DDL statement leaves a partially upgraded table.
            jdbc.execute("alter table " + table + " add column category varchar(40)");
            jdbc.update("insert into " + table + " values('b',1,'new','reviewed')");
            assertThatThrownBy(() -> PluginSchema.apply(db, original, extended, plan)).isInstanceOf(IllegalStateException.class);
            var retry = PluginSchema.inspect(db, original, extended);
            assertThat(retry.steps()).extracting(PluginSchema.Step::kind).containsExactly("BACKFILL");
            PluginSchema.apply(db, original, extended, retry);
            assertThat(PluginSchema.inspect(db, original, extended).steps()).isEmpty();
            new PluginDataSource(db, extended);
            new PluginDataSource(db, original);
            assertThat(jdbc.queryForList("select category from " + table + " order by tenant_id", String.class))
                    .containsExactly("unclassified", "reviewed");
        }
    }

    @Test void destructiveChangesUnownedTablesAndDisabledInitializationNeverChangeSchema() {
        var ns = new PluginDatabase.Namespace(TABLE_PREFIX,"demo_",null,true);
        var db = new PluginDatabase(pool,pool,ns);
        new PluginDataSource(db, original);
        var validationOnly = new PluginDatabase(pool,null,new PluginDatabase.Namespace(TABLE_PREFIX,"demo_",null,false));
        var plan = PluginSchema.inspect(validationOnly, original, extended);
        assertThat(plan.executable()).isFalse();
        assertThatThrownBy(() -> PluginSchema.apply(validationOnly, original, extended, plan))
                .isInstanceOf(IllegalStateException.class);
        var wrongPool = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        new PluginDataSource(new PluginDatabase(wrongPool, wrongPool, ns), original);
        var wrong = new PluginDatabase(pool, wrongPool, ns);
        assertThat(PluginSchema.inspect(wrong, original, extended).problem()).isEqualTo("MIGRATION_TARGET_MISMATCH");
        for (String invalid : List.of(extended.declaration().replace("VARCHAR(100)", "VARCHAR(5)"),
                extended.declaration().replace("\"primaryKey\":\"id\"", "\"primaryKey\":\"name\""),
                extended.declaration().replace("\"name\":\"name\"", "\"name\":\"title\""),
                extended.declaration().replace(",\"nullable\":true,\"backfill\":\"unclassified\"", ""))) {
            assertThat(PluginSchema.inspect(db, original, snapshot(invalid)).executable()).isFalse();
        }
        jdbc.update("update demo__summer_owner set plugin_id='other'");
        assertThat(PluginSchema.inspect(db, original, extended).executable()).isFalse();
        assertThatThrownBy(() -> jdbc.queryForList("select category from demo_asset"))
                .isInstanceOf(org.springframework.jdbc.BadSqlGrammarException.class);
    }

    @Test void requireReviewedOwnershipForEachTenantAndIdAndNeverGuessOrOverwriteIt() {
        var db = new PluginDatabase(pool, pool, new PluginDatabase.Namespace(TABLE_PREFIX,"owners_",null,true));
        new PluginDataSource(db, original);
        jdbc.update("insert into owners_asset values('alpha',1,'a'),('beta',1,'b')");
        var scoped = snapshot(PluginRecordScopeTest.DOC);
        var missing = PluginSchema.inspect(db, original, scoped);
        assertThat(missing.problem()).isEqualTo("OWNERSHIP_REQUIRED");
        assertThat(missing.steps().getLast().rows()).isEqualTo(2);
        var a = new PluginSchema.Assignment("amy", "east");
        var b = new PluginSchema.Assignment("bob", "west");
        PluginSchema.Ownership resolved = row -> row.tenant().equals("alpha") ? a : b;
        var plan = PluginSchema.inspect(db, original, scoped, resolved);
        assertThat(plan.executable()).isTrue();
        assertThatThrownBy(() -> PluginSchema.apply(db, original, scoped, plan, row -> a))
                .isInstanceOf(IllegalStateException.class);
        PluginSchema.apply(db, original, scoped, plan, resolved);
        new PluginDataSource(db, scoped);
        assertThat(jdbc.queryForList("select owner_id from owners_asset order by tenant_id", String.class))
                .containsExactly("amy","bob");
        new PluginDataSource(db, original);
        jdbc.update("insert into owners_asset(tenant_id,id,name) values('alpha',2,'later')");
        assertThatThrownBy(() -> new PluginDataSource(db, scoped)).isInstanceOf(IllegalStateException.class);
        var retry = PluginSchema.inspect(db, original, scoped, resolved);
        assertThat(retry.steps()).singleElement().satisfies(item -> assertThat(item.rows()).isOne());
        PluginSchema.apply(db, original, scoped, retry, resolved);
        assertThat(jdbc.queryForList("select owner_id from owners_asset order by tenant_id,id", String.class))
                .containsExactly("amy","amy","bob");
    }
}
