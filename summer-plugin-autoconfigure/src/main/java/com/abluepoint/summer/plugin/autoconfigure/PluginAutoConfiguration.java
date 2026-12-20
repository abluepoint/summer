package com.abluepoint.summer.plugin.autoconfigure;

import com.abluepoint.summer.plugin.api.PluginRuntime;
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
    @Bean(destroyMethod = "close")
    @Lazy
    @ConditionalOnMissingBean
    PluginRuntime pluginRuntime(PluginProperties properties) {
        return PluginRuntime.open(properties.store(), properties.workDirectory(), properties.timeout());
    }
}
