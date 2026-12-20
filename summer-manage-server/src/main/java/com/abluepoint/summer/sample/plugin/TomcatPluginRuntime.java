package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.plugin.autoconfigure.PluginProperties;
import org.apache.catalina.webresources.TomcatURLStreamHandlerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/** Use Tomcat's existing factory. Felix must not replace the JVM-global URL handlers. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "summer.plugin", name = "enabled", havingValue = "true")
class TomcatPluginRuntime {
    @Bean(destroyMethod = "close")
    @Lazy
    PluginRuntime embeddedPluginRuntime(PluginProperties properties) {
        return PluginRuntime.open(properties.store(), properties.workDirectory(), properties.timeout(),
                TomcatURLStreamHandlerFactory.getInstance()::addUserFactory);
    }
}
