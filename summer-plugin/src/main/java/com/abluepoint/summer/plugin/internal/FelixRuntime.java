package com.abluepoint.summer.plugin.internal;

import com.abluepoint.summer.plugin.api.*;
import com.abluepoint.summer.plugin.spi.*;
import org.osgi.framework.Bundle;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.wiring.BundleWiring;
import org.osgi.framework.namespace.PackageNamespace;

import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.abluepoint.summer.plugin.internal.ArtifactStore.require;

public final class FelixRuntime implements PluginRuntime {
    private final NodeFramework node;
    private final long timeout;
    private final Map<String, Deployment> deployments = new ConcurrentHashMap<>();
    private final Map<String, String> identities = new HashMap<>();
    private volatile boolean closed;
    private boolean needsRecovery;

    public FelixRuntime(Path store, Path workDirectory, Duration timeout,
                        java.util.function.Consumer<java.net.URLStreamHandlerFactory> handlers) {
        this.timeout = timeout.toMillis();
        try {
            node = new NodeFramework(workDirectory, store, this.timeout, handlers);
        } catch (Exception | LinkageError e) {
            throw failure("Cannot initialize embedded OSGi", e);
        }
    }

    @Override public synchronized PluginSnapshot inspect(PluginRelease release) {
        return validate(release).snapshot();
    }

    private ArtifactStore.Inspected validate(PluginRelease release) {
        checkOpen();
        if (needsRecovery) throw new IllegalStateException("Unresolved installation failure");
        try {
            var inspected = node.store().inspect(release);
            var candidates = new HashMap<String, String>();
            candidates.put(release.featureName() + "/" + release.version(), release.artifactDigest());
            for (var a : release.artifacts()) candidates.put("bundle:" + a.symbolicName() + "/" + a.version(), a.sha256());
            release.shared().forEach((id, a) -> candidates.put("shared:" + id + "/" + a.version(), a.sha256()));
            for (Deployment d : deployments.values()) {
                if (d.release.equals(release)) continue;
                require(!d.release.pluginId().equals(release.pluginId()), "Plugin already prepared");
                release.shared().forEach((id, a) -> require(!d.release.shared().containsKey(id)
                        || a.equals(d.release.shared().get(id)), "Incompatible shared feature"));
                for (var a : release.artifacts()) {
                    boolean shared = release.shared().entrySet().stream().anyMatch(entry ->
                            a.equals(entry.getValue()) && a.equals(d.release.shared().get(entry.getKey())));
                    if (!shared) require(d.release.artifacts().stream().noneMatch(b ->
                            b.symbolicName().equals(a.symbolicName())), "Conflicting bundle identity");
                }
                inspected.exports().forEach((pkg, a) -> require(!d.inspected.exports().containsKey(pkg)
                        || a.equals(d.inspected.exports().get(pkg)), "Conflicting package provider"));
            }
            candidates.forEach((key, value) -> require(value.equals(identities.getOrDefault(key, value)),
                    "Immutable version has different content"));
            identities.putAll(candidates);
            return inspected;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw failure("Invalid plugin artifact", e);
        }
    }

    @Override public synchronized PluginSnapshot prepare(PluginRelease release) {
        var inspected = validate(release);
        var previous = deployments.get(release.pluginId());
        if (previous != null) {
            if (!previous.healthy()) throw new IllegalStateException("Stale deployment must be released");
            return previous.snapshot;
        }
        try {
            node.features().install(release);
            var deployment = new Deployment(release, inspected);
            deployments.put(release.pluginId(), deployment);
            return deployment.snapshot;
        } catch (Exception | LinkageError error) {
            try { node.features().uninstall(release); }
            catch (Exception cleanup) { needsRecovery = true; error.addSuppressed(cleanup); }
            throw failure("Feature preparation failed", error);
        }
    }

    @Override public synchronized void activate(Revision revision) {
        checkOpen();
        var d = deployments.get(revision.pluginId());
        require(d != null && d.release.artifactDigest().equals(revision.artifactDigest())
                && revision.revision() > 0 && !d.draining && d.healthy()
                && (d.active == null || revision.equals(d.active)), "Revision is not prepared");
        d.active = revision;
    }

    @Override public boolean ready(Revision revision) {
        var d = deployments.get(revision.pluginId());
        return d != null && d.accepts(revision);
    }

    @Override public PluginResult invoke(Revision revision, String endpoint, PluginRequest request, PluginAccess access) {
        return withDeployment(revision, d -> {
            var ref = d.services.get(endpoint);
            require(ref != null, "Undeclared endpoint");
            var service = node.endpoints().getService(ref);
            if (service == null) throw new IllegalStateException("Plugin service lost");
            var scoped = new ScopedAccess(access);
            try {
                return Objects.requireNonNull(service.invoke(request, scoped));
            } finally {
                scoped.delegate = null;
            }
        });
    }

    @Override public byte[] asset(Revision revision, String page, Asset asset) {
        return withDeployment(revision, d -> {
            var data = d.assets.get(page + "/" + asset.name().toLowerCase(Locale.ROOT));
            require(data != null, "Undeclared resource");
            return data.clone();
        });
    }

    private <T> T withDeployment(Revision revision, Function<Deployment, T> action) {
        var d = deployments.get(revision.pluginId());
        if (d == null || !d.calls.readLock().tryLock()) throw new IllegalStateException("Plugin unavailable");
        try {
            if (!d.accepts(revision)) throw new IllegalStateException("Inactive plugin revision");
            T result = action.apply(d);
            if (!d.accepts(revision)) throw new IllegalStateException("Plugin changed during call");
            return result;
        } finally {
            d.calls.readLock().unlock();
        }
    }

    private static final class ScopedAccess implements PluginAccess {
        private final Thread owner = Thread.currentThread();
        private PluginAccess delegate;
        ScopedAccess(PluginAccess delegate) { this.delegate = Objects.requireNonNull(delegate); }
        @Override public Map<String, ?> read(String id) {
            if (Thread.currentThread() != owner || delegate == null) throw new IllegalStateException("Expired plugin call");
            return new PluginResult(delegate.read(id)).values();
        }
    }

    @Override public synchronized void release(PluginRelease release) {
        checkOpen();
        var d = deployments.get(release.pluginId());
        if (d == null) return;
        require(d.release.equals(release), "Cannot release another revision");
        d.drain();
        try {
            node.features().uninstall(release);
            deployments.remove(release.pluginId());
        } catch (Exception e) {
            throw failure("Cannot release feature", e);
        }
    }

    @Override public synchronized Set<String> installedBundles() {
        checkOpen();
        return node.bundles().stream().map(b -> b.getSymbolicName() + "/" + b.getVersion())
                .collect(Collectors.toUnmodifiableSet());
    }

    private void checkOpen() {
        if (closed) throw new IllegalStateException("Plugin runtime closed");
    }

    @Override public synchronized void close() {
        if (closed) return;
        deployments.values().forEach(d -> d.draining = true);
        deployments.values().forEach(Deployment::drain);
        try {
            node.close();
            deployments.clear();
            closed = true;
        } catch (Exception e) {
            throw failure("Cannot stop plugin runtime", e);
        }
    }

    private static IllegalStateException failure(String message, Throwable cause) {
        if (cause instanceof InterruptedException) Thread.currentThread().interrupt();
        return new IllegalStateException(message, cause);
    }

    private final class Deployment {
        final PluginRelease release;
        final ArtifactStore.Inspected inspected;
        final Bundle main;
        final PluginSnapshot snapshot;
        final List<Bundle> bundles;
        final Map<String, ServiceReference<PluginEndpoint>> services;
        final Map<String, byte[]> assets = new HashMap<>();
        final ReentrantReadWriteLock calls = new ReentrantReadWriteLock();
        volatile Revision active;
        volatile boolean draining;

        Deployment(PluginRelease release, ArtifactStore.Inspected inspected) throws Exception {
            this.release = release;
            this.inspected = inspected;
            var installed = node.bundles();
            bundles = release.artifacts().stream().map(a -> installed.stream().filter(b ->
                    b.getSymbolicName().equals(a.symbolicName()) && b.getVersion().toString().equals(a.version())
                            && b.getState() == Bundle.ACTIVE
                            && java.net.URI.create(b.getLocation()).equals(node.store().file(a).toUri())).findFirst().orElseThrow()).toList();
            main = bundles.getFirst();
            for (Bundle bundle : bundles) {
                var wiring = bundle.adapt(BundleWiring.class);
                for (var wire : wiring.getRequiredWires(PackageNamespace.PACKAGE_NAMESPACE)) {
                    var provider = wire.getProviderWiring().getBundle();
                    require(provider.getBundleId() == 0 || bundles.contains(provider), "Unapproved package provider");
                }
            }
            services = references();
            require(services.keySet().equals(inspected.snapshot().endpoints()), "Endpoint declaration mismatch");
            var handlers = new HashMap<String, String>();
            for (var ref : services.values()) {
                var endpoint = node.endpoints().getService(ref);
                require(endpoint != null && org.osgi.framework.FrameworkUtil.getBundle(endpoint.getClass()) == main,
                        "Endpoint implementation belongs to another bundle");
                endpoint.verify();
                handlers.put((String) ref.getProperty("summer.endpoint.id"), endpoint.getClass().getName()
                        + "#invoke(PluginRequest,PluginAccess):PluginResult");
            }
            var source = inspected.snapshot();
            snapshot = new PluginSnapshot(source.pluginId(), source.displayName(), source.domain(),
                    source.declaration(), source.endpoints(), source.pages(), handlers);
            for (var file : inspected.files().entrySet()) {
                var page = inspected.snapshot().pages().get(file.getKey().split("/")[0]);
                var digest = file.getKey().endsWith("/module") ? page.moduleDigest() : page.styleDigest();
                try (var in = main.getEntry(file.getValue()).openStream()) {
                    var bytes = ArtifactStore.read(in, ArtifactStore.MAX_ASSET);
                    require(ArtifactStore.digest(bytes).equals(digest), "Installed UI differs from approved artifact");
                    assets.put(file.getKey(), bytes);
                }
            }
            require(healthy(), "Plugin not ready");
        }

        Map<String, ServiceReference<PluginEndpoint>> references() {
            var refs = node.endpoints().getServiceReferences();
            if (refs == null) return Map.of();
            var result = new HashMap<String, ServiceReference<PluginEndpoint>>();
            for (var ref : refs) {
                if (ref.getBundle() != main) continue;
                var key = ref.getProperty("summer.endpoint.id");
                require(key instanceof String id && result.put(id, ref) == null, "Invalid or duplicate endpoint");
            }
            return Map.copyOf(result);
        }

        boolean healthy() {
            try {
                return bundles.stream().allMatch(b -> b.getState() == Bundle.ACTIVE) && services.equals(references());
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }

        boolean accepts(Revision revision) {
            return !closed && !draining && revision.equals(active) && healthy();
        }

        void drain() {
            draining = true;
            active = null;
            try {
                if (!calls.writeLock().tryLock(timeout, TimeUnit.MILLISECONDS))
                    throw new IllegalStateException("Timed out waiting for active plugin calls");
                calls.writeLock().unlock();
            } catch (InterruptedException e) {
                throw failure("Interrupted waiting for plugin calls", e);
            }
        }
    }
}
