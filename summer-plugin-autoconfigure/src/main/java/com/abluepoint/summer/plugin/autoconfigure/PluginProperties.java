package com.abluepoint.summer.plugin.autoconfigure;

import com.abluepoint.summer.plugin.api.PluginRelease;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/** Only operator-maintained settings may supply the approved release list. */
@ConfigurationProperties("summer.plugin")
public record PluginProperties(boolean enabled, Path store, Path workDirectory,
                               @DefaultValue("10s") Duration timeout, List<PluginRelease> approved) {
    public PluginProperties {
        approved = approved == null ? List.of() : List.copyOf(approved);
        if (enabled && (store == null || workDirectory == null)) {
            throw new IllegalArgumentException("summer.plugin.store and work-directory are required");
        }
    }
}
