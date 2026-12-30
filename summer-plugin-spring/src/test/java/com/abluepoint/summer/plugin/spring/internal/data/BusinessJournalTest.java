package com.abluepoint.summer.plugin.spring.internal.data;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.api.PluginInvocation;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase;
import com.abluepoint.summer.plugin.spring.api.PluginJournal;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

class BusinessJournalTest {
    private final DriverManagerDataSource source = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
    private final JdbcTemplate db = new JdbcTemplate(source);
    private final PluginDatabase database = new PluginDatabase(source, source,
            new PluginDatabase.Namespace(PluginDatabase.Mode.SCHEMA, null, "trial", true));
    private final PluginSnapshot snapshot = new PluginSnapshot("ledger","Asset ledger","TENANT", """
            {"backend":"spring-mvc","domain":"TENANT","extensions":{
              "summer.http.endpoint@1":[{"id":"add","method":"POST"}],
              "summer.data.resource@2":[{"id":"asset","primaryKey":"id","write":["add"],
                "scope":{"owner":"owner_id","department":"department_id"},
                "columns":[{"name":"id","type":"BIGINT"},{"name":"owner_id","type":"VARCHAR(128)"},
                {"name":"department_id","type":"VARCHAR(64)"}]}]}}
            """, Set.of("add"),Map.of(),Map.of());
    private final BusinessJournal journal = new BusinessJournal(database, PluginTables.prepare(database, snapshot),
            snapshot.pluginId(), new JdbcTransactionManager(source));
    private final PluginInvocation.Command command = new PluginInvocation.Command("install", "actor", "2.0.0", 2, "retry-key");
    private final PluginRequest request = new PluginRequest("request", Map.of("name","private business value"), "alpha");

    @Test void concurrentRetriesCommitOneAssetAndOneReceiptAndReplayAcrossReceiverFailure() throws Exception {
        var calls = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var race = new CyclicBarrier(2);
            Callable<Object> submit = () -> {
                race.await(5,TimeUnit.SECONDS);
                return journal.execute("add", request, command, "scope", () -> {
                    int value = calls.incrementAndGet();
                    db.update("insert into trial.asset values('alpha',?,'actor','org')",value);
                    return new BusinessJournal.Result(Map.of("id", value),true);
                }, () -> {});
            };
            var a = pool.submit(submit);
            var b = pool.submit(submit);
            assertThat(a.get(10,TimeUnit.SECONDS)).isEqualTo(Map.of("id",1));
            assertThat(b.get(10,TimeUnit.SECONDS)).isEqualTo(Map.of("id",1));
        }
        assertThat(calls.get()).isOne();
        assertThat(journal.summary("install").pending()).isOne();
        var ids = new HashSet<String>();
        assertThatThrownBy(() -> journal.deliver("install", event -> {
            ids.add(event.eventId());
            throw new IllegalStateException("Receiver disconnected after commit");
        })).hasMessageContaining("disconnected");
        assertThat(journal.summary("install").pending()).isOne();
        journal.deliver("install", event -> {
            assertThat(ids.add(event.eventId())).isFalse();
            assertThat(event.actor()).isEqualTo("actor");
            assertThat(event.tenant()).isEqualTo("alpha");
            assertThat(event.version()).isEqualTo("2.0.0");
            assertThat(event.operation()).isEqualTo("add");
            assertThat(event.toString()).doesNotContain("private business value", "retry-key");
        });
        assertThat(journal.summary("install").pending()).isZero();
        assertThat(journal.summary("install").committed()).isOne();
        assertThatThrownBy(() -> journal.execute("add", request, command, "revoked", () -> null, () -> {}))
                .isInstanceOf(SummerException.class);
        var different = new PluginRequest("retry",Map.of("name","different"),"alpha");
        assertThatThrownBy(() -> journal.execute("add", different, command, "scope", () -> null, () -> {}))
                .isInstanceOf(SummerException.class);
        assertThat(db.queryForObject("select count(*) from trial.asset",Integer.class)).isOne();
    }

    @Test void rollbackEvenAfterTheLastStatementLeavesNoBusinessOrAuditRows() {
        assertThatThrownBy(() -> journal.execute("add", request, command, "scope", () -> {
            db.update("insert into trial.asset values('alpha',1,'actor','org')");
            throw new IllegalStateException("Rollback");
        }, () -> {})).hasMessage("Rollback");
        assertThat(db.queryForObject("select count(*) from trial.asset",Integer.class)).isZero();
        assertThat(journal.summary("install")).isEqualTo(new PluginJournal.Summary(0,0));
    }
}
