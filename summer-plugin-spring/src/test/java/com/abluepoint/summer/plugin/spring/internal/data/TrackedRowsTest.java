package com.abluepoint.summer.plugin.spring.internal.data;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.api.*;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase;
import com.abluepoint.summer.plugin.spring.api.PluginRows;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class TrackedRowsTest {
    private static final PluginSnapshot SNAPSHOT = new PluginSnapshot("ledger","Ledger","TENANT","""
            {"pluginId":"ledger","backend":"spring-mvc","domain":"TENANT","extensions":{
              "summer.http.endpoint@1":[{"id":"create","method":"POST"},{"id":"rename","method":"PUT"},
                {"id":"remove","method":"DELETE"},{"id":"detail","method":"GET","path":"/assets/{id}/detail",
                 "fields":[{"param":"id","style":"pluginRecordId","source":"PATH"}]}],
              "summer.data.resource@2":[{"id":"asset","primaryKey":"id",
                "scope":{"owner":"owner_id","department":"department_id"},
                "columns":[{"name":"id","type":"VARCHAR(64)"},{"name":"name","type":"VARCHAR(120)"},
                  {"name":"version","type":"BIGINT"},{"name":"owner_id","type":"VARCHAR(128)"},
                  {"name":"department_id","type":"VARCHAR(64)"}],"read":["detail"],"write":["create","rename","remove"]}],
              "summer.cache.detail@1":[{"id":"detail","resource":"asset","version":"version","columns":["id","name","version"]}]
            }}
            """,Set.of("create","rename","remove","detail"),Map.of(),Map.of());
    private static final PluginInvocation.Records SELF = new PluginInvocation.Records(1,false,true,"alice",Set.of(),"sales");
    private static final PluginInvocation.Records OTHER = new PluginInvocation.Records(2,false,true,"bob",Set.of(),"ops");

    @ParameterizedTest @ValueSource(booleans = {true,false})
    void identityAndRevisionFollowTheBusinessTransactionAndNeverEscapeTheCurrentRange(boolean schema) {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        var db = new PluginDatabase(source,source,schema
                ? new PluginDatabase.Namespace(PluginDatabase.Mode.SCHEMA,null,"trial",true)
                : new PluginDatabase.Namespace(PluginDatabase.Mode.TABLE_PREFIX,"trial_",null,true));
        var data = new PluginDataSource(db,SNAPSHOT);
        var jdbc = new JdbcTemplate(data);
        var tx = new TransactionTemplate(new JdbcTransactionManager(source));
        var rows = PluginRows.open(db,SNAPSHOT,"detail","detail");
        Runnable create = () -> data.during("create","alpha",()->{},(r,a)->SELF,()->
                jdbc.update("insert into asset(id,name,version) values(?,?,1)","same","desk"));
        tx.executeWithoutResult(s -> create.run());
        var first = rows.stamp("alpha","same",SELF);
        assertThat(first.version()).isOne();
        assertThat(rows.projection("alpha","same",SELF,first)).containsOnlyKeys("id","name","version").containsEntry("name","desk");
        assertThatThrownBy(()->rows.stamp("alpha","same",OTHER)).isInstanceOf(SummerException.class);
        assertThatThrownBy(()->rows.stamp("beta","same",SELF)).isInstanceOf(SummerException.class);
        var selected = data.during("detail","alpha",()->{},(r,a)->SELF,()->jdbc.queryForMap("select * from asset"));
        assertThat(selected).hasSize(5);
        Runnable rename = () -> data.during("rename","alpha",()->{},(r,a)->SELF,()->
                jdbc.update("update asset set name=? where id=?","updated","same"));
        tx.executeWithoutResult(s->{rename.run();s.setRollbackOnly();});
        assertThat(rows.stamp("alpha","same",SELF)).isEqualTo(first);
        tx.executeWithoutResult(s->rename.run());
        var next = rows.stamp("alpha","same",SELF);
        assertThat(next.instance()).isEqualTo(first.instance());
        assertThat(next.change()).isGreaterThan(first.change());
        assertThatThrownBy(()->rows.projection("alpha","same",SELF,first)).isInstanceOf(SummerException.class);
        tx.executeWithoutResult(s->data.during("remove","alpha",()->{},(r,a)->SELF,()->
                jdbc.update("delete from asset where id=?","same")));
        assertThatThrownBy(()->rows.stamp("alpha","same",SELF)).isInstanceOf(SummerException.class);
        tx.executeWithoutResult(s->create.run());
        var recreated = rows.stamp("alpha","same",SELF);
        assertThat(recreated.instance()).isNotEqualTo(first.instance());
        assertThat(recreated.version()).isEqualTo(first.version());
        assertThatThrownBy(()->rows.projection("alpha","same",SELF,first)).isInstanceOf(SummerException.class);
    }
}
