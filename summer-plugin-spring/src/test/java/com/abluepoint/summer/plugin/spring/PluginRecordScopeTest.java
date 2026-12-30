package com.abluepoint.summer.plugin.spring;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.api.PluginInvocation;
import com.abluepoint.summer.plugin.api.PluginInvocation.Records;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase;
import com.abluepoint.summer.plugin.spring.internal.data.PluginDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.*;

class PluginRecordScopeTest {
    static final String DOC = """
          {"backend":"spring-mvc","domain":"TENANT","extensions":{
            "summer.http.endpoint@1":[{"id":"list","method":"GET"},{"id":"add","method":"POST"},
                {"id":"edit","method":"PUT"},{"id":"remove","method":"DELETE"}],
            "summer.data.resource@2":[{"id":"asset","primaryKey":"id","read":["list"],"write":["add","edit","remove"],
              "scope":{"owner":"owner_id","department":"department_id"},
              "columns":[{"name":"id","type":"BIGINT"},{"name":"name","type":"VARCHAR(100)"},
                {"name":"owner_id","type":"VARCHAR(128)","nullable":true},
                {"name":"department_id","type":"VARCHAR(64)","nullable":true}]}]}}
          """;
    private final DriverManagerDataSource source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
    private final JdbcTemplate physical = new JdbcTemplate(source);
    private final TransactionTemplate tx = new TransactionTemplate(new JdbcTransactionManager(source));
    private final PluginDatabase db = new PluginDatabase(source, source,
            new PluginDatabase.Namespace(PluginDatabase.Mode.TABLE_PREFIX,"sc_",null,true));
    private final PluginSnapshot snapshot = new PluginSnapshot("scoped","Scoped","TENANT",DOC,
            Set.of("list","add","edit","remove"),Map.of(),Map.of());
    private final PluginDataSource pool = new PluginDataSource(db, snapshot);
    private final JdbcTemplate sql = new JdbcTemplate(pool);
    private final Records self = new Records(1,false,true,"jo",Set.of(),"eng");
    private final Records none = new Records(2,false,false,"jo",Set.of(),"eng");
    private final AtomicReference<Records> scope = new AtomicReference<>(self);

    private <T> T run(String operation, Supplier<T> work) {
        return pool.during(operation,"alpha",() -> {}, (table,action) -> scope.get(), () -> tx.execute(status -> work.get()));
    }

    @Test void rangePrecedesPaginationCountAndMutationsAndCannotBeSetByTheBundle() {
        physical.update("""
                insert into sc_asset values ('alpha',1,'hidden','someone','ops'),('alpha',2,'mine','jo','eng'),
                   ('alpha',3,'team','peer','eng'),('beta',2,'other','jo','eng')
                """);
        assertThat(run("list", () -> sql.queryForList("select id from asset where id=? or id>? order by id limit ? offset ?",
                Long.class,1,0,1,0))).containsExactly(2L);
        assertThat(run("list", () -> sql.queryForObject("select count(*) from asset", Integer.class))).isOne();
        assertThat(run("edit", () -> sql.update("update asset set name=? where id=?", "forbidden", 1))).isZero();
        assertThat(run("remove", () -> sql.update("delete from asset where id=?", 3))).isZero();
        assertThat(run("edit", () -> sql.update("update asset set name=? where id=?", "allowed", 2))).isOne();
        assertThatThrownBy(() -> run("add", () -> sql.update("insert into asset(id,name,owner_id) values(?,?,?)",4,"x","peer")))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> run("edit", () -> sql.update("update asset set department_id=? where id=?","ops",2)))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(run("add", () -> sql.update("insert into asset(id,name) values(?,?)",4,"new"))).isOne();
        assertThat(physical.queryForMap("select owner_id,department_id from sc_asset where id=4"))
                .containsEntry("OWNER_ID","jo").containsEntry("DEPARTMENT_ID","eng");
        scope.set(new Records(1,false,false,"jo",Set.of("ops"),"eng"));
        assertThat(run("list", () -> sql.queryForList("select id from asset",Long.class))).containsExactly(1L);
        assertThatThrownBy(() -> run("add", () -> sql.update("insert into asset(id,name) values(?,?)",5,"outside")))
                .isInstanceOf(SummerException.class);
        scope.set(none);
        assertThat(run("list", () -> sql.queryForObject("select count(*) from asset", Integer.class))).isZero();
        assertThatThrownBy(() -> run("remove", () -> sql.update("delete from asset where id=?",2))).isInstanceOf(SummerException.class);
        assertThat(physical.queryForList("select name from sc_asset order by tenant_id,id",String.class))
                .containsExactly("hidden","allowed","team","new","other");
    }

    @Test void revokedBetweenDmlAndCommitRollsBackAndUnassignedRecordsBlockActivation() {
        assertThatThrownBy(() -> run("add", () -> {
            sql.update("insert into asset(id,name) values(?,?)",1,"temporary");
            scope.set(none);
            return 1;
        })).isInstanceOf(SummerException.class);
        assertThat(physical.queryForObject("select count(*) from sc_asset",Integer.class)).isZero();
        physical.update("insert into sc_asset(tenant_id,id,name) values ('alpha',1,'unassigned')");
        assertThatThrownBy(() -> new PluginDataSource(db, snapshot)).isInstanceOf(IllegalStateException.class);
        scope.set(new Records(3,true,false,"jo",Set.of(),"eng"));
        assertThat(run("list", () -> sql.queryForObject("select count(*) from asset", Integer.class))).isZero();
    }
}
