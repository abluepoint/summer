package com.abluepoint.summer.sample.numbering;

import static org.assertj.core.api.Assertions.assertThat;

import com.abluepoint.summer.sample.numbering.NumberStore.Key;
import com.abluepoint.summer.sample.numbering.NumberStore.Range;
import com.abluepoint.summer.sample.numbering.NumberStore.Ticket;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

@EnabledIfEnvironmentVariable(named = "SUMMER_NUMBER_REDIS_PASSWORD", matches = ".+")
class RedisNumberRangesTest {
    @Test
    void twoClientsRaceAtBoundariesAndOldLoaderCannotOverwriteNewRange() {
        var config = new RedisStandaloneConfiguration("127.0.0.1", 6379);
        config.setDatabase(Integer.parseInt(System.getenv().getOrDefault("SUMMER_NUMBER_REDIS_DB", "12")));
        config.setPassword(System.getenv("SUMMER_NUMBER_REDIS_PASSWORD"));
        var factory = new LettuceConnectionFactory(config);
        factory.afterPropertiesSet();
        String prefix = "summer:allocation-test:" + UUID.randomUUID();
        var redis = new StringRedisTemplate(factory);
        var a = new RedisNumberRanges(redis, prefix);
        var b = new RedisNumberRanges(new StringRedisTemplate(factory), prefix);
        var k = Key.IDS;
        long base = 9_007_199_254_740_993L;
        try (var workers = Executors.newFixedThreadPool(8)) {
            var load = a.take(k);
            assertThat(load.state()).isEqualTo("load");
            assertThat(b.take(k).state()).isEqualTo("wait");
            assertThat(a.publish(k, load.token(), new Range(base, 1), 128)).isTrue();
            var jobs = IntStream.range(0, 128).mapToObj(i ->
                    CompletableFuture.supplyAsync(() -> (i % 2 == 0 ? a : b).take(k).ticket().serial(), workers)).toList();
            var values = jobs.stream().map(CompletableFuture::join).sorted().toList();
            assertThat(values).containsExactlyElementsOf(IntStream.rangeClosed(1,128).mapToObj(i -> base + i).toList());
            var expired = b.take(k);
            assertThat(expired.state()).isEqualTo("load");
            redis.delete(k.cacheKey(prefix));
            var replacement = a.take(k);
            assertThat(b.publish(k, expired.token(), new Range(base + 128, 2), 128)).isFalse();
            assertThat(a.publish(k, replacement.token(), new Range(base + 256, 3), 128)).isTrue();
            b.discard(new Ticket(k, base + 1, 1, load.token()));
            assertThat(b.take(k).ticket().serial()).isEqualTo(base + 257);
            assertThat(a.publish(k, replacement.token(), new Range(base + 256, 3), 128)).isFalse();
            assertThat(a.take(k).ticket().serial()).isEqualTo(base + 258);
        } finally {
            try { redis.delete(k.cacheKey(prefix)); } finally { factory.destroy(); }
        }
    }
}
