package com.abluepoint.summer.plugin.api;

import com.abluepoint.summer.plugin.internal.FelixRuntime;
import com.abluepoint.summer.plugin.spi.PluginAccess;
import com.abluepoint.summer.plugin.spi.PluginTask;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import com.abluepoint.summer.plugin.spi.PluginResult;

import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.Set;

/** Node-local runtime. The host must authorize each invocation against the current publication. */
public interface PluginRuntime extends AutoCloseable {
    int MAX_UPLOAD_BYTES = 64 * 1024 * 1024;

    static PluginRuntime open(Path store, Path workDirectory, Duration timeout) {
        return open(store, workDirectory, timeout, null);
    }

    static PluginRuntime open(Path store, Path workDirectory, Duration timeout,
                              java.util.function.Consumer<java.net.URLStreamHandlerFactory> handlers) {
        return open(store, workDirectory, timeout, handlers, null);
    }

    static PluginRuntime open(Path store, Path workDirectory, Duration timeout,
                              java.util.function.Consumer<java.net.URLStreamHandlerFactory> handlers,
                              PluginApplication.Factory applications) {
        return open(store, workDirectory, timeout, handlers, applications, java.util.List.of());
    }

    static PluginRuntime open(Path store, Path workDirectory, Duration timeout,
                              java.util.function.Consumer<java.net.URLStreamHandlerFactory> handlers,
                              PluginApplication.Factory applications,
                              Collection<? extends ExtensionPoint<?>> extensions) {
        return new FelixRuntime(store, workDirectory, timeout, handlers, applications, extensions);
    }

    record Revision(String pluginId, String artifactDigest, long revision) {}
    /** Node-local metadata. Bundle IDs are transient and never identify an installation. */
    record BundleInfo(long id, String state, String name, String vendor, String description) {}
    /** An unexecuted package preview. Retain the immutable bytes only on explicit installation. */
    interface Upload extends AutoCloseable {
        PluginSnapshot snapshot();
        PluginRelease release();
        default PluginRelease.Artifact main() { return release().main(); }
        String name();
        String vendor();
        String description();
        /** Reject an expired or altered preview with an IllegalArgumentException. */
        void retain();
        @Override void close();
    }
    enum Asset { MODULE, STYLE }

    Upload inspectUpload(InputStream input);
    PluginSnapshot inspect(PluginRelease release);
    PluginSnapshot prepare(PluginRelease release);
    void activate(Revision revision);
    boolean ready(Revision revision);
    default java.util.Optional<BundleInfo> mainBundle(Revision revision) { return java.util.Optional.empty(); }
    PluginResult invoke(Revision revision, String endpoint, PluginRequest request, PluginAccess access);
    Object invokeHttp(Revision revision, String endpoint, PluginRequest request, PluginAccess access);
    void executeTask(Revision revision, PluginTask.Context task);
    byte[] asset(Revision revision, String page, Asset asset);
    void release(PluginRelease release);
    Set<String> installedBundles();
    @Override void close();
}
