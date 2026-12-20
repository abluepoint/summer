package com.abluepoint.summer.plugin.api;

import com.abluepoint.summer.plugin.internal.FelixRuntime;
import com.abluepoint.summer.plugin.spi.PluginAccess;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import com.abluepoint.summer.plugin.spi.PluginResult;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;

/** Node-local runtime. The host must authorize each invocation against the current publication. */
public interface PluginRuntime extends AutoCloseable {
    static PluginRuntime open(Path store, Path workDirectory, Duration timeout) {
        return open(store, workDirectory, timeout, null);
    }

    static PluginRuntime open(Path store, Path workDirectory, Duration timeout,
                              java.util.function.Consumer<java.net.URLStreamHandlerFactory> handlers) {
        return new FelixRuntime(store, workDirectory, timeout, handlers);
    }

    record Revision(String pluginId, String artifactDigest, long revision) {}
    enum Asset { MODULE, STYLE }

    PluginSnapshot inspect(PluginRelease release);
    PluginSnapshot prepare(PluginRelease release);
    void activate(Revision revision);
    boolean ready(Revision revision);
    PluginResult invoke(Revision revision, String endpoint, PluginRequest request, PluginAccess access);
    byte[] asset(Revision revision, String page, Asset asset);
    void release(PluginRelease release);
    Set<String> installedBundles();
    @Override void close();
}
