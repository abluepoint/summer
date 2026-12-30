package com.abluepoint.summer.plugin.autoconfigure;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.file.Path;
import java.time.Duration;

/** Operator-owned locations. Package identity is read from the uploaded main bundle. */
@ConfigurationProperties("summer.plugin")
public record PluginProperties(boolean enabled, Path store, Path workDirectory, @DefaultValue("10s") Duration timeout) {
    public PluginProperties {
        if (enabled && workDirectory == null)
            throw new IllegalArgumentException("summer.plugin.work-directory is required");
    }
}
