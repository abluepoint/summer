package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.autoconfigure.PluginProperties;
import com.abluepoint.summer.plugin.spring.api.SpringPluginFactory;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.RemovalCause;
import com.github.benmanes.caffeine.cache.Scheduler;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import java.time.Duration;

/** Short-lived previews belong to the account that uploaded the bytes. */
@Service
final class PluginCatalog {
    private record Key(String actor, String plugin, String version, String digest) {}
    private final boolean enabled;
    private final ObjectProvider<SpringPluginFactory> spring;
    private final Cache<Key,PluginRuntime.Upload> uploads = Caffeine.newBuilder()
            .maximumSize(16).expireAfterWrite(Duration.ofMinutes(15))
            .scheduler(Scheduler.systemScheduler()).executor(Runnable::run)
            .removalListener((Key key, PluginRuntime.Upload file, RemovalCause cause) -> {
                if (file != null) file.close();
            }).build();

    PluginCatalog(ObjectProvider<PluginProperties> configuration, ObjectProvider<SpringPluginFactory> spring) {
        this.spring = spring;
        enabled = configuration.getIfAvailable() != null;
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

    void remember(Authentication actor, PluginRuntime.Upload upload) {
        var release = upload.release();
        uploads.put(new Key(actor.getName(), release.pluginId(), release.version(), release.artifactDigest()), upload);
    }

    PluginRuntime.Upload preview(Authentication actor, String id, String version, String digest) {
        var upload = uploads.getIfPresent(new Key(actor.getName(), id, version, digest));
        if (upload == null)
            throw SummerException.withMessage(PluginReturnCode.UNTRUSTED, "Upload the matching plugin package before installation");
        return upload;
    }

    void discard(Authentication actor, String id, String version, String digest) {
        uploads.invalidate(new Key(actor.getName(), id, version, digest));
    }

    @PreDestroy void close() { uploads.invalidateAll(); }
}
