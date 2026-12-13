package com.abluepoint.summer.cache;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

class SummerCacheManagerTest {
    static CachePolicy policy(CachePolicy.Scope scope, CachePolicy.Consistency consistency, int age) {
        var ttl = Duration.ofMinutes(1);
        return new CachePolicy(scope,consistency,ttl,ttl,Duration.ofMillis(age),100,10000,
                true,consistency != CachePolicy.Consistency.STRICT,Duration.ofMillis(60),false,0);
    }
    final RedisCacheStore store = mock(RedisCacheStore.class);
    final CacheVersions db = mock(CacheVersions.class);
    final CacheScope a = CacheScope.tenant("A");
    final CacheScope b = CacheScope.tenant("B");
    final SummerCacheManager cache = new SummerCacheManager("demo",Map.of(
        "books",policy(CachePolicy.Scope.TENANT, CachePolicy.Consistency.BOUNDED,60000),
        "short",policy(CachePolicy.Scope.TENANT, CachePolicy.Consistency.BOUNDED,50),
        "grants",policy(CachePolicy.Scope.AUTHORIZATION, CachePolicy.Consistency.STRICT,5000)),
        k -> a,new ObjectMapper(),store,db);
    SummerCacheManagerTest() { when(store.write(any(),any(),anyLong())).thenReturn(true); }

    @Test void hundredThousandHitsNeverTouchRedisOrDatabase() {
        var registry = new SimpleMeterRegistry();
        cache.bindTo(registry);
        var book = cache.get("books","1",String.class,()->"author");
        clearInvocations(store,db);
        for (int i=0;i<100000;i++)
            assertThat(cache.get("books","1",String.class,()->{throw new AssertionError();})).isSameAs(book);
        verifyNoInteractions(store,db);
        assertThat(cache.statistics().localHits()).isEqualTo(100000);
        assertThat(registry.get("summer.cache.region.hits").tags("tier","local","area","books")
                .functionCounter().count()).isEqualTo(100000);
    }

    @Test void tenantSubjectAndProofAreSeparateAndMissingContextFails() {
        assertThat(cache.get(a,"books","1",String.class,()->"a")).isEqualTo("a");
        assertThat(cache.get(b,"books","1",String.class,()->"b")).isEqualTo("b");
        for (String user : new String[]{"foo","bar"}) for (String proof : new String[]{"1:2","1:3"}) {
            var scope = new CacheScope(CachePolicy.Scope.AUTHORIZATION,"ENTERPRISE:A",null,user,proof);
            assertThat(cache.get(scope,"grants","read",String.class,()->user+proof)).isEqualTo(user+proof);
        }
        assertThatThrownBy(()->cache.get(a,"grants","read",String.class,()->"no")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->CacheScope.tenant(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThat(CacheScope.digest("a:b","c")).isNotEqualTo(CacheScope.digest("a","b:c"));
    }

    @Test void racingInvalidationCannotReinstallTheOldVersion() {
        AtomicInteger attempts = new AtomicInteger();
        when(db.advance(any())).thenAnswer(call -> {
            String tag = call.getArgument(0);
            when(db.current(any())).thenReturn(Map.of(tag,1L));
            return new CacheVersions.Change(tag,1,0);
        });
        String value = cache.get("books","1",String.class,()->{
            if (attempts.incrementAndGet()==1) {
                cache.evict("books","1");
                return "old";
            }
            return "new";
        });
        assertThat(value).isEqualTo("new");
        assertThat(cache.statistics().rejected()).isOne();
        verify(store,times(1)).write(any(),any(),anyLong());
    }

    @Test void leaseExpiryAndRedisFailureNeverReuseStaleValues() throws Exception {
        cache.get("short","1",String.class,()->"old");
        Thread.sleep(90);
        when(store.read(any())).thenThrow(new IllegalStateException());
        assertThat(cache.get("short","1",String.class,()->"new")).isEqualTo("new");
        assertThat(cache.statistics().failures()).isOne();
    }

    @Test void nullExpiresAndExceptionsAreNotNegativeEntries() throws Exception {
        assertThat(cache.get("books","a",String.class,()->null)).isNull();
        assertThat(cache.get("books","a",String.class,()->"wrong")).isNull();
        Thread.sleep(100);
        assertThat(cache.get("books","a",String.class,()->"fresh")).isEqualTo("fresh");
        assertThatThrownBy(()->cache.get("books","x",String.class,()->{throw new SecurityException();}))
                .isInstanceOf(SecurityException.class);
        assertThat(cache.get("books","x",String.class,()->"ok")).isEqualTo("ok");
    }

    @Test void hundredConcurrentRequestsLoadOnce() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = new java.util.ArrayList<Future<String>>();
            for (int i=0;i<100;i++) tasks.add(pool.submit(() -> cache.get("books","same",String.class,()->{
                calls.incrementAndGet();
                java.util.concurrent.locks.LockSupport.parkNanos(20_000_000);
                return "ok";
            })));
            for (var result:tasks) assertThat(result.get(5,TimeUnit.SECONDS)).isEqualTo("ok");
        }
        assertThat(calls).hasValue(1);
    }

    @Test void outboxIsAtomicAndDelayedAcknowledgementDoesNotClearNewerChanges() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:cache;MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(source);
        jdbc.execute("create table summer_cache_version(tag_id varchar(64) primary key,cache_namespace varchar(64),revision bigint,delivered_revision bigint,changed_at_ms bigint,pending boolean)");
        var versions = new JdbcCacheVersions(source, "test");
        var manager = new SummerCacheManager("test",Map.of("books", policy(CachePolicy.Scope.TENANT,
                CachePolicy.Consistency.BOUNDED,60000)), n->a,new ObjectMapper(),store,versions);
        manager.get("books","1",String.class,()->"before");
        tx.executeWithoutResult(s -> {manager.evict("books","1");s.setRollbackOnly();});
        assertThat(versions.pending(1)).isEmpty();
        verify(store,never()).publish(any());
        assertThat(manager.get("books","1",String.class,()->"unexpected")).isEqualTo("before");
        doThrow(new IllegalStateException()).when(store).publish(any());
        tx.executeWithoutResult(s -> manager.evict("books","1"));
        var first = versions.pending(1).getFirst();
        tx.executeWithoutResult(s -> manager.evict("books","1"));
        versions.published(first);
        assertThat(versions.pending(1).getFirst().version()).isEqualTo(2);
        doNothing().when(store).publish(any());
        manager.dispatch();
        assertThat(versions.backlog()).isZero();
        assertThat(manager.get("books","1",String.class,()->"after")).isEqualTo("after");
    }
}
