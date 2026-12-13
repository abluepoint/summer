package com.abluepoint.summer.sample.cache;

import com.abluepoint.summer.cache.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "summer.sample.parameter-events.scheduling-enabled=false",
        "summer.security.storage.keys=memory"
})
@Testcontainers(disabledWithoutDocker = true)
class VersionedTwoLevelCacheRedisIntegrationTest {
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired StringRedisTemplate redis;
    @Autowired javax.sql.DataSource data;
    @Autowired org.springframework.transaction.PlatformTransactionManager tx;
    private final String namespace = "redis-test-" + java.util.UUID.randomUUID();
    @org.junit.jupiter.api.BeforeEach void schema() {
        new org.springframework.jdbc.core.JdbcTemplate(data).execute(
            "create table if not exists summer_cache_version(tag_id varchar(64) primary key,cache_namespace varchar(64),revision bigint,delivered_revision bigint,changed_at_ms bigint,pending boolean)");
    }

    private SummerCacheManager node(StringRedisTemplate redis, ObjectMapper mapper, Duration ttl, String nodeId) {
        var policy = CacheObservationTest.policy(ttl);
        return new SummerCacheManager(namespace, Map.of("dictionary",policy,"system-parameter",policy),
            ignored -> CacheScope.tenant("ent-acme"),mapper,new RedisCacheStore(redis,namespace,nodeId),
            new JdbcCacheVersions(data, namespace));
    }
    @Autowired ObjectMapper objectMapper;

    @Test
    void twoNodesShareL2AndVersionInvalidationMakesOldEntriesUnreachable() {
        var nodeA = node(
                redis, objectMapper, Duration.ofMinutes(1), "node-a");
        var nodeB = node(
                redis, objectMapper, Duration.ofMinutes(1), "node-b");
        AtomicInteger nodeBLoads = new AtomicInteger();

        assertThat(nodeA.get(CacheScope.tenant("ent-acme"), "dictionary", "customer-segment", String.class,
                () -> "old")).isEqualTo("old");
        assertThat(nodeB.get(CacheScope.tenant("ent-acme"), "dictionary", "customer-segment", String.class,
                () -> {
                    nodeBLoads.incrementAndGet();
                    return "unexpected";
                })).isEqualTo("old");
        assertThat(nodeBLoads).hasValue(0);

        new org.springframework.transaction.support.TransactionTemplate(tx).executeWithoutResult(s -> nodeA.evictAll("dictionary"));
        nodeB.consume();

        assertThat(nodeB.get(CacheScope.tenant("ent-acme"), "dictionary", "customer-segment", String.class,
                () -> {
                    nodeBLoads.incrementAndGet();
                    return "new";
                })).isEqualTo("new");
        assertThat(nodeBLoads).hasValue(1);
    }

    @Test
    void invalidatingOneTenantLeavesTheOtherTenantsSameKeyWarmOnBothNodes() {
        var a=node(redis,objectMapper,Duration.ofMinutes(1),"tenant-node-a");
        var b=node(redis,objectMapper,Duration.ofMinutes(1),"tenant-node-b");
        assertThat(a.get(CacheScope.tenant("ent-alpha"),"dictionary","same-key",String.class,()->"alpha")).isEqualTo("alpha");
        assertThat(a.get(CacheScope.tenant("ent-beta"),"dictionary","same-key",String.class,()->"beta")).isEqualTo("beta");
        assertThat(b.get(CacheScope.tenant("ent-alpha"),"dictionary","same-key",String.class,()->"wrong")).isEqualTo("alpha");
        assertThat(b.get(CacheScope.tenant("ent-beta"),"dictionary","same-key",String.class,()->"wrong")).isEqualTo("beta");
        new org.springframework.transaction.support.TransactionTemplate(tx).executeWithoutResult(s -> a.evictAll(CacheScope.tenant("ent-alpha"),"dictionary"));
        b.consume();
        assertThat(b.get(CacheScope.tenant("ent-alpha"),"dictionary","same-key",String.class,()->"new-alpha")).isEqualTo("new-alpha");
        assertThat(b.get(CacheScope.tenant("ent-beta"),"dictionary","same-key",String.class,()->"wrong")).isEqualTo("beta");
    }

    @Test
    void l1AndL2ExpireAfterConfiguredTtl() throws InterruptedException {
        var cache = node(
                redis, objectMapper, Duration.ofMillis(50), "ttl-node");
        AtomicInteger loads = new AtomicInteger();

        assertThat(cache.get(CacheScope.tenant("ent-acme"), "system-parameter", "short-lived", String.class,
                () -> "value-" + loads.incrementAndGet())).isEqualTo("value-1");
        Thread.sleep(120);
        assertThat(cache.get(CacheScope.tenant("ent-acme"), "system-parameter", "short-lived", String.class,
                () -> "value-" + loads.incrementAndGet())).isEqualTo("value-2");
        assertThat(loads).hasValue(2);
    }
}
