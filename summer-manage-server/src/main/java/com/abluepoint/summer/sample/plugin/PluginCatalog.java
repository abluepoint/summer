package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.plugin.api.PluginRelease;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spring.api.SpringPluginFactory;
import com.abluepoint.summer.plugin.autoconfigure.PluginProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
final class PluginCatalog {
    private final boolean enabled;
    private final ObjectProvider<SpringPluginFactory> spring;
    private final Map<String, PluginRelease> approved = new HashMap<>();

    PluginCatalog(ObjectProvider<PluginProperties> configuration, ObjectProvider<SpringPluginFactory> spring) {
        this.spring = spring;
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

    PluginDatabaseView database(PluginSnapshot snapshot) {
        var tables = snapshot.dataResources().stream().map(r -> new PluginTableView(r.id(),
                r.read().stream().sorted().toList(), r.write().stream().sorted().toList(), r.scope())).toList();
        if (tables.isEmpty()) return null;
        var mode = java.util.Optional.ofNullable(spring.getIfAvailable())
                .flatMap(factory -> factory.databaseMode(snapshot.pluginId())).map(Enum::name).orElse("UNBOUND");
        return new PluginDatabaseView(mode, tables);
    }

    List<PluginRelease> approvedReleases() { return List.copyOf(approved.values()); }

    List<ApprovedPluginRelease> releases(Map<String, String> installed) {
        return approved.values().stream()
                .sorted(Comparator.comparing(PluginRelease::pluginId).thenComparing((a, b) -> b.compareVersionTo(a.version())))
                .map(r -> new ApprovedPluginRelease(r.pluginId(), r.publisher(), r.version(), r.artifactDigest(),
                        change(r, installed.get(r.pluginId())), r.main().symbolicName(), r.artifacts().size()))
                .toList();
    }

    static String change(PluginRelease target, String installed) {
        if (installed == null) return "REGISTER";
        int order = target.compareVersionTo(installed);
        return order > 0 ? "UPGRADE" : order < 0 ? "ROLLBACK" : "CURRENT";
    }

    PluginRelease approved(String id, String version, String digest) {
        PluginRelease release = approved.get(id + "/" + version);
        return release != null && release.artifactDigest().equals(digest) ? release : null;
    }
}
