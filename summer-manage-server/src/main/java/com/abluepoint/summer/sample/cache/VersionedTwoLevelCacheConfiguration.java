package com.abluepoint.summer.sample.cache;

import com.abluepoint.summer.cache.SummerCacheManager;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(VersionedTwoLevelCacheProperties.class)
class VersionedTwoLevelCacheConfiguration {
    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
            name = "summer.cache.enabled", havingValue = "false", matchIfMissing = true)
    SummerCacheManager disabledSummerCache() {
        return SummerCacheManager.disabled();
    }

    @Bean
    VersionedTwoLevelCache versionedTwoLevelCache(SummerCacheManager manager) {
        return new VersionedTwoLevelCache(manager);
    }
}
