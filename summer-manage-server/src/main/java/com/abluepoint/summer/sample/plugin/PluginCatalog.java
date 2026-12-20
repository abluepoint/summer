package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.plugin.api.PluginRelease;
import com.abluepoint.summer.plugin.autoconfigure.PluginProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;

@Service
final class PluginCatalog {
    private final boolean enabled;
    private final Map<String, PluginRelease> approved = new HashMap<>();

    PluginCatalog(ObjectProvider<PluginProperties> configuration) {
        var settings = configuration.getIfAvailable();
        enabled = settings != null;
        if (!enabled) return;
        var publishers = new HashMap<String, String>();
        for (var release : settings.approved()) {
            String id = release.pluginId();
            String previous = publishers.putIfAbsent(id, release.publisher());
            if (previous != null && !previous.equals(release.publisher())
                    || approved.putIfAbsent(id + "/" + release.version(), release) != null) {
                throw new IllegalArgumentException("Ambiguous trusted plugin identity: " + id);
            }
        }
    }

    boolean osgiEnabled() { return enabled; }

    PluginRelease approved(String id, String version, String digest) {
        PluginRelease release = approved.get(id + "/" + version);
        return release != null && release.artifactDigest().equals(digest) ? release : null;
    }
}
