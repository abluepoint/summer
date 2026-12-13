package com.abluepoint.summer.cache.autoconfigure;

import com.abluepoint.summer.cache.*;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;
import javax.sql.DataSource;
import java.util.LinkedHashMap;
import java.util.Map;

@AutoConfiguration
@EnableAspectJAutoProxy
@ConditionalOnProperty(name="summer.cache.enabled", havingValue="true")
@EnableConfigurationProperties(SummerCacheProperties.class)
public class SummerCacheAutoConfiguration {
    @Bean @ConditionalOnMissingBean
    CacheScopeResolver cacheScopeResolver() {
        return name -> CacheScope.global(); // Other regions reject this context.
    }

    @Bean @ConditionalOnMissingBean
    SummerCacheManager summerCacheManager(SummerCacheProperties properties, CacheScopeResolver resolver,
            ObjectProvider<ObjectMapper> json, ObjectProvider<StringRedisTemplate> redis,
            ObjectProvider<CacheVersions> versions, ObjectProvider<DataSource> data) {
        Map<String,CachePolicy> regions = new LinkedHashMap<>();
        if (properties.regions() == null || properties.regions().isEmpty())
            throw new IllegalArgumentException("Declare summer.cache.regions before enabling caching");
        properties.regions().forEach((name,region) -> regions.put(name,region.policy()));
        boolean shared = properties.mode() == SummerCacheProperties.Mode.TWO_LEVEL;
        return new SummerCacheManager(properties.namespace(),regions,resolver,json.getIfAvailable(ObjectMapper::new),
                shared ? new RedisCacheStore(redis.getObject(),properties.namespace(),properties.nodeId()) : null,
                shared ? versions.getIfAvailable(() -> new JdbcCacheVersions(data.getObject(),properties.namespace())) : null);
    }

    @Bean
    CacheAdvice summerCacheAdvice(SummerCacheManager cache, ObjectProvider<PlatformTransactionManager> tx) {
        return new CacheAdvice(cache,tx);
    }

    @Bean
    @ConditionalOnProperty(name="summer.cache.metrics", matchIfMissing=true)
    MeterBinder summerCacheMetrics(ObjectProvider<SummerCacheManager> manager) {
        return registry -> manager.getObject().bindTo(registry);
    }

    @Bean
    @ConditionalOnProperty(name="summer.cache.worker", matchIfMissing=true)
    CacheWorker summerCacheWorker(SummerCacheManager manager, SummerCacheProperties properties) {
        return new CacheWorker(manager,properties);
    }
}
