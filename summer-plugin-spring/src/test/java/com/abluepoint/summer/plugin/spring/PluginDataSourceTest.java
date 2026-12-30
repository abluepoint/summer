package com.abluepoint.summer.plugin.spring;

import com.abluepoint.summer.plugin.api.PluginDataResource;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase.Namespace;
import com.abluepoint.summer.plugin.spring.internal.data.PluginDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

import static com.abluepoint.summer.plugin.spring.api.PluginDatabase.Mode.*;
import static org.assertj.core.api.Assertions.*;

class PluginDataSourceTest {
    private static final String JSON = """
        {"backend":"spring-mvc","extensions":{
          "summer.http.endpoint@1":[{"id":"list","method":"GET"},{"id":"save","method":"POST"}],
          "summer.data.resource@1":[{"id":"asset","primaryKey":"id","read":["list","save"],"write":["save"],
            "columns":[{"name":"id","type":"BIGINT"},{"name":"name","type":"VARCHAR(100)"},
              {"name":"version","type":"INTEGER"}]}]}}
        """;
    private final DriverManagerDataSource host = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
    private final JdbcTemplate jdbc = new JdbcTemplate(host);
    private final Namespace alpha = new Namespace(TABLE_PREFIX,"alpha_",null,true);
    private final Namespace beta = new Namespace(SCHEMA,null,"beta_db",true);

    private PluginDataSource app(String id, Namespace ns, String domain) {
        return new PluginDataSource(new PluginDatabase(host, host, ns),
                new PluginSnapshot(id, id, domain, JSON, Set.of("list","save"), Map.of(), Map.of()));
    }

    @Test void bothModesAndTenantsCanUseIdenticalKeysAndLogicalSql() {
        var a = app("alpha", alpha, "TENANT");
        var b = app("beta", beta, "TENANT");
        for (var ds : List.of(a,b)) {
            var template = new JdbcTemplate(ds);
            for (String tenant : List.of("north", "south")) {
                String name = (a == ds ? "a" : "b") + tenant;
                ds.during("save", tenant, () -> template.update("insert into asset(id,name,version) values(?,?,1)", 1L,name));
                ds.during("save", tenant, () -> template.update(
                        "update asset set name=?,version=version+1 where id=? and version=?",name + "2",1,1));
                var rows = ds.during("list", tenant, () -> template.queryForList(
                        "SELECT * FROM asset WHERE id = ? OR id > ? ORDER BY id DESC LIMIT ? OFFSET ?", 1,0,2,0));
                assertThat(rows).hasSize(1);
                assertThat(rows.getFirst().get("name")).isEqualTo(name+"2");
                assertThat(rows.getFirst()).doesNotContainKey("tenant_id");
                assertThat(ds.during("list", tenant, () -> template.queryForObject("select count(*) from asset", Long.class))).isOne();
            }
        }
        assertThat(jdbc.queryForList("select name from alpha_asset order by name",String.class))
                .containsExactly("anorth2","asouth2");
        assertThat(jdbc.queryForList("select name from beta_db.asset order by name",String.class))
                .containsExactly("bnorth2","bsouth2");
        assertThat(a.during("save", "north", () -> new NamedParameterJdbcTemplate(a)
                .update("delete from asset where id=:id", Map.of("id",1)))).isOne();
        assertThat(jdbc.queryForList("select tenant_id from alpha_asset",String.class)).containsExactly("south");
        assertThat(jdbc.queryForObject("select count(*) from beta_db.asset",Integer.class)).isEqualTo(2);
        var restored = app("alpha", new Namespace(TABLE_PREFIX,"alpha_",null,false), "TENANT");
        assertThat(restored.during("list","south",() -> new JdbcTemplate(restored)
                .queryForObject("select name from asset where id=?",String.class,1))).isEqualTo("asouth2");
    }

    @Test void rawJdbcAndTemplateShareCommitAndRollback() {
        var ds = app("alpha", alpha, "TENANT");
        var template = new JdbcTemplate(ds);
        var tx = new TransactionTemplate(new JdbcTransactionManager(host));
        for (boolean rollback : List.of(true,false)) {
            ds.during("save","team", () -> tx.execute(status -> {
                try (var connection = ds.getConnection();
                     var insert = connection.prepareStatement("insert into asset(id,name,version) values(?,?,1)")) {
                    for (int i = 1; i <= 2; i++) {
                        insert.clearParameters();
                        insert.setInt(1,i);
                        insert.setString(2,"book");
                        insert.addBatch();
                    }
                    assertThat(insert.executeBatch()).hasSize(2);
                } catch (SQLException e) { throw new AssertionError(e); }
                assertThat(template.queryForObject("select count(*) from asset",Integer.class)).isEqualTo(2);
                if (rollback) status.setRollbackOnly();
                return null;
            }));
            assertThat(jdbc.queryForObject("select count(*) from alpha_asset",Integer.class)).isEqualTo(rollback ? 0 : 2);
        }
        tx.setReadOnly(true);
        assertThatThrownBy(() -> ds.during("save","team", () -> tx.execute(status ->
                template.update("delete from asset where id=?",1)))).hasRootCauseMessage("Read-only plugin transaction");
    }

    @Test void inactiveRevisionRollsBackBeforeCommit() {
        var ds = app("alpha", alpha, "TENANT");
        var client = JdbcClient.create(ds);
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        var tx = new TransactionTemplate(new JdbcTransactionManager(host));
        assertThatThrownBy(() -> ds.during("save", "north", () -> {
            if (!active.get()) throw new IllegalStateException("inactive");
        }, () -> tx.execute(status -> {
            assertThat(client.sql("insert into asset(id,name,version) values(:id,:name,1)")
                    .param("id", 11L).param("name", "desk").update()).isOne();
            active.set(false);
            return null;
        }))).hasMessage("inactive");
        assertThat(jdbc.queryForObject("select count(*) from alpha_asset",Integer.class)).isZero();
    }

    @Test void refusesToAdoptOrAlterExistingTables() {
        jdbc.execute("create table alpha_asset(id bigint primary key)");
        jdbc.update("insert into alpha_asset values(13)");
        assertThatThrownBy(() -> app("alpha",alpha,"TENANT"))
                .hasRootCauseMessage("Cannot claim existing plugin tables");
        assertThatThrownBy(() -> app("alpha",new Namespace(TABLE_PREFIX,"alpha_",null,false),"TENANT"))
                .hasRootCauseMessage("Plugin primary key mismatch");
        assertThat(jdbc.queryForObject("select id from alpha_asset", Long.class)).isEqualTo(13);
        app("beta",beta,"TENANT");
        jdbc.execute("alter table beta_db.asset alter column name varchar(7) not null");
        assertThatThrownBy(() -> app("beta",beta,"TENANT"))
                .hasRootCauseMessage("Plugin column type or nullability mismatch");
    }

    @Test void restrictedJdbcCannotRouteOutsideTheCurrentOperation() throws Exception {
        var ds = app("alpha", alpha, "TENANT");
        assertThatThrownBy(ds::getConnection).isInstanceOf(SQLException.class);
        assertThatThrownBy(() -> ds.during("list",null, () -> 1)).isInstanceOf(IllegalStateException.class);
        var leaked = ds.during("list","team", () -> {
            try {
                var c = ds.getConnection();
                for (String input : List.of("select * from summer_plugin", "select * from beta_db.asset",
                        "select * from alpha_asset","select tenant_id from asset","delete from asset",
                        "select id from asset; select 1", "update asset set tenant_id=?",
                        "select * from asset union select * from asset", "select * from asset where id in (select id from asset)",
                        "select * from asset /* extra */", "drop table asset", "use beta_db")) {
                    assertThatThrownBy(() -> c.prepareStatement(input)).as(input).isInstanceOf(SQLException.class);
                }
                assertThatThrownBy(() -> c.setSchema("other")).isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> c.setCatalog("other")).isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> c.unwrap(Connection.class)).isInstanceOf(SQLException.class);
                assertThatThrownBy(c::getMetaData).isInstanceOf(SQLException.class);
                assertThatThrownBy(c::commit).isInstanceOf(SQLException.class);
                var stmt = c.prepareStatement("select * from asset where id=?");
                assertThat(stmt.getConnection()).isSameAs(c);
                assertThatThrownBy(() -> stmt.setString(2,"other")).isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> stmt.execute("delete from asset")).isInstanceOf(SQLException.class);
                stmt.setInt(1,1);
                var rows = stmt.executeQuery();
                assertThat(rows.getStatement()).isSameAs(stmt);
                assertThatThrownBy(() -> rows.deleteRow()).isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> rows.unwrap(ResultSet.class)).isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> rows.getMetaData().unwrap(ResultSetMetaData.class)).isInstanceOf(SQLException.class);
                assertThat(CompletableFuture.supplyAsync(() -> {
                    try { c.createStatement(); return false; } catch (SQLException denied) { return true; }
                }).join()).isTrue();
                return c;
            } catch (SQLException e) { throw new AssertionError(e); }
        });
        assertThat(leaked.isClosed()).isTrue();
        assertThatThrownBy(leaked::createStatement).isInstanceOf(SQLException.class);
    }

    @Test void platformTableHasNoTenantColumnAndCannotBeReallocated() {
        var app = app("alpha",alpha,"PLATFORM");
        app.during("save",null, () -> new JdbcTemplate(app).update("insert into asset(id,name,version) values(?,?,1)",1,"desk"));
        assertThat(jdbc.queryForMap("select * from alpha_asset")).hasSize(3);
        assertThatThrownBy(() -> app("other",alpha,"PLATFORM")).hasRootCauseMessage("Plugin namespace belongs to another application or domain");
        assertThatThrownBy(() -> app("alpha",alpha,"TENANT")).hasRootCauseMessage("Plugin namespace belongs to another application or domain");
        assertThatThrownBy(() -> app("other",new Namespace(SCHEMA,null,"missing",false),"TENANT"))
                .hasRootCauseMessage("Plugin table missing");
        assertThatThrownBy(() -> app.during("save","wrong", () -> 1)).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("select name from alpha_asset",String.class)).isEqualTo("desk");
    }

    @Test void invalidBindingsAndUntrustedDdlAreRejected() {
        for (String prefix : List.of("","a.","x;","summer_","a b_","ALPHA_"))
            assertThatThrownBy(() -> new Namespace(TABLE_PREFIX,prefix,null,true)).isInstanceOf(IllegalArgumentException.class);
        var collision = new Namespace(TABLE_PREFIX,"alpha_sub_",null,true);
        for (var n : List.of(alpha, collision))
            assertThatThrownBy(() -> PluginDatabase.validate(Map.of("alpha",new PluginDatabase(host,host,alpha),
                    "other",new PluginDatabase(host,host,n)))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PluginDatabase.validate(Map.of("alpha",new PluginDatabase(host,host,beta),
                "other",new PluginDatabase(host,host,beta)))).isInstanceOf(IllegalArgumentException.class);
        for (String bad : List.of(JSON.replace("VARCHAR(100)", "VARCHAR(100);DROP TABLE asset"),
                JSON.replace("BIGINT","LONG TEXT"), JSON.replace("\"asset\"","\"other.asset\""),
                JSON.replace("\"primaryKey\"", "\"schema\":\"admin\",\"primaryKey\""),
                JSON.replace("\"write\":[\"save\"]","\"write\":[\"list\"]"),
                JSON.replace("\"version\"","\"tenant_id\""))) {
            assertThatThrownBy(() -> PluginDataResource.parse(bad)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test void aDedicatedSchemaCannotOverlapTheSharedPrefixNamespace() {
        jdbc.execute("create schema shared_test");
        host.setSchema("SHARED_TEST");
        var same = new Namespace(SCHEMA,null,"shared_test",false);
        assertThatThrownBy(() -> PluginDatabase.validate(Map.of("alpha",new PluginDatabase(host,host,alpha),
                "second",new PluginDatabase(host,host,same))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("overlaps shared");
    }
}
