package com.abluepoint.summer.plugin.autoconfigure;

import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.plugin.api.ExtensionPoint;
import com.abluepoint.summer.plugin.spring.api.SpringPluginFactory;
import com.abluepoint.summer.plugin.spring.api.PluginDatabaseProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;

@AutoConfiguration
@ConditionalOnProperty(prefix = "summer.plugin", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(PluginProperties.class)
public class PluginAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    SpringPluginFactory springPluginFactory(ObjectProvider<PlatformTransactionManager> transactions,
                                             ObjectProvider<PluginDatabaseProvider> databases) {
        return new SpringPluginFactory(transactions.getIfUnique(), databases.getIfAvailable(() -> id -> null));
    }

    @Bean(destroyMethod = "close")
    @Lazy
    @ConditionalOnMissingBean
    PluginRuntime pluginRuntime(PluginProperties properties, SpringPluginFactory applications,
                                ObjectProvider<ExtensionPoint<?>> points) {
        return PluginRuntime.open(properties.store(), properties.workDirectory(), properties.timeout(), null, applications,
                points.orderedStream().toList());
    }
}
