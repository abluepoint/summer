package com.abluepoint.summer.sample.development;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "summer.development.local-files", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(LocalProjectFilesConfiguration.Settings.class)
class LocalProjectFilesConfiguration {
    @Bean
    ProjectFiles localProjectFiles(Settings settings) {
        return new LocalRuntimeProjectFiles(settings.runtimeId(), settings.pythonExecutable(), settings.grants());
    }

    @ConfigurationProperties("summer.development.local-files")
    record Settings(UUID runtimeId, Path pythonExecutable, List<Grant> grants) {}

    record Grant(String enterpriseId, UUID projectId, Path root, Set<String> readers, Set<String> writers) {}
}
