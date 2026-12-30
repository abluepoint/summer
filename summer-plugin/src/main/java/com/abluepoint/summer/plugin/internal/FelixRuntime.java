package com.abluepoint.summer.plugin.internal;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.api.*;
import com.abluepoint.summer.plugin.spi.*;
import org.osgi.framework.Bundle;
import org.osgi.framework.Constants;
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
    private final Map<PluginRelease, Handles> incomplete = new LinkedHashMap<>();
    private volatile boolean closed;
    private boolean needsRecovery;

    public FelixRuntime(Path store, Path workDirectory, Duration timeout,
                        java.util.function.Consumer<java.net.URLStreamHandlerFactory> handlers,
                        PluginApplication.Factory applications, Collection<? extends ExtensionPoint<?>> extensions) {
        this.timeout = timeout.toMillis();
        try {
            node = new NodeFramework(workDirectory, store, this.timeout, handlers, applications,
                    new ExtensionRegistry(extensions));
        } catch (Exception | LinkageError e) {
            throw failure("Cannot initialize embedded OSGi", e);
        }
    }

    @Override public Upload inspectUpload(java.io.InputStream input, Collection<PluginRelease> approved) {
        checkOpen();
        return node.store().inspectUpload(input, approved);
    }

    @Override public synchronized PluginSnapshot inspect(PluginRelease release) {
        return validate(release).snapshot();
    }

    private ArtifactStore.Inspected validate(PluginRelease release) {
        checkOpen();
        if (needsRecovery) throw new IllegalStateException("Unresolved installation failure");
        if (incomplete.keySet().stream().anyMatch(item -> item.pluginId().equals(release.pluginId())))
            throw new IllegalStateException("Previous extension cleanup is pending");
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
            if (previous.draining || !previous.healthy())
                throw new IllegalStateException("Stale deployment must be released");
            return previous.snapshot;
        }
        try {
            node.features().install(release);
            var deployment = new Deployment(release, inspected);
            deployments.put(release.pluginId(), deployment);
            return deployment.snapshot;
        } catch (Exception | Error error) {
            try { node.features().uninstall(release); }
            catch (Exception cleanup) { needsRecovery = true; error.addSuppressed(cleanup); }
            if (error instanceof Error fatal && !(fatal instanceof LinkageError)) throw fatal;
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

    @Override public Optional<BundleInfo> mainBundle(Revision revision) {
        var deployment = deployments.get(revision.pluginId());
        if (closed || deployment == null || !revision.equals(deployment.active)) return Optional.empty();
        var main = deployment.main;
        var state = switch (main.getState()) {
            case Bundle.UNINSTALLED -> "UNINSTALLED";
            case Bundle.INSTALLED -> "INSTALLED";
            case Bundle.RESOLVED -> "RESOLVED";
            case Bundle.STARTING -> "STARTING";
            case Bundle.STOPPING -> "STOPPING";
            case Bundle.ACTIVE -> "ACTIVE";
            default -> "UNKNOWN";
        };
        // Only descriptive headers. Do not return bundle locations, implementation names or raw headers.
        var headers = main.getHeaders();
        if (closed || !revision.equals(deployment.active)) return Optional.empty();
        return Optional.of(new BundleInfo(main.getBundleId(), state, headers.get(Constants.BUNDLE_NAME),
                headers.get(Constants.BUNDLE_VENDOR), headers.get(Constants.BUNDLE_DESCRIPTION)));
    }

    @Override @SuppressWarnings("unchecked")
    public PluginResult invoke(Revision revision, String endpoint, PluginRequest request, PluginAccess access) {
        var value = invokeHttp(revision, endpoint, request, access);
        require(value instanceof Map<?,?>, "Use invokeHttp for non-object responses");
        return new PluginResult((Map<String,?>) value);
    }

    @Override public Object invokeHttp(Revision revision, String endpoint, PluginRequest request, PluginAccess access) {
        return withDeployment(revision, d -> {
            require(d.snapshot.endpoints().contains(endpoint), "Undeclared endpoint");
            var scoped = new ScopedAccess(access, () -> d.accepts(revision), d.configuration.get(endpoint));
            try {
                if (d.application != null)
                    return PluginResult.copyJson(d.application.invoke(endpoint, request, scoped));
                var service = node.endpoints().getService(d.services.get(endpoint));
                if (service == null) throw new IllegalStateException("Plugin service lost");
                return Objects.requireNonNull(service.invoke(request, scoped)).values();
            } finally {
                scoped.delegate = null;
                scoped.active = null;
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

    private static final class ScopedAccess implements PluginInvocation, PublishedConfiguration {
        private final Thread owner = Thread.currentThread();
        private final PluginConfigurationRead configuration;
        private PluginAccess delegate;
        private java.util.function.BooleanSupplier active;
        ScopedAccess(PluginAccess delegate, java.util.function.BooleanSupplier active, PluginConfigurationRead configuration) {
            this.delegate = Objects.requireNonNull(delegate);
            this.active = active;
            this.configuration = configuration;
        }
        @Override public void requireActive() {
            if (Thread.currentThread() != owner || delegate == null || !active.getAsBoolean())
                throw new IllegalStateException("Expired plugin call");
            delegate.requireActive();
        }
        @Override public Map<String, ?> read(String id) {
            requireActive();
            return new PluginResult(delegate.read(id)).values();
        }
        @Override public PublishedConfiguration configuration() {
            requireActive();
            if (configuration == null) throw new SummerException(CommonReturnCode.FORBIDDEN);
            return this;
        }
        @Override public Records records(String resource, String action) {
            requireActive();
            if (!(delegate instanceof PluginInvocation invocation)) throw new SummerException(CommonReturnCode.FORBIDDEN);
            return invocation.records(resource, action);
        }
        @Override public Command command() {
            requireActive();
            if (!(delegate instanceof PluginInvocation invocation)) throw new SummerException(CommonReturnCode.FORBIDDEN);
            return invocation.command();
        }
        @Override public List<Option> dictionary(String code) {
            requireActive();
            if (configuration == null || code == null || !configuration.dictionaries().contains(code))
                throw new SummerException(CommonReturnCode.FORBIDDEN);
            var result = List.copyOf(delegate.configuration().dictionary(code));
            requireActive();
            return result;
        }
        @Override public int integer(String key) {
            requireActive();
            if (configuration == null || key == null || !configuration.parameters().contains(key))
                throw new SummerException(CommonReturnCode.FORBIDDEN);
            int result = delegate.configuration().integer(key);
            requireActive();
            return result;
        }
    }

    @Override public synchronized void release(PluginRelease release) {
        checkOpen();
        var pending = incomplete.get(release);
        if (pending != null) {
            pending.close();
            incomplete.remove(release);
        }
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
        for (var pending : List.copyOf(incomplete.keySet())) release(pending);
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

    /** A failed close does not prevent earlier contributions from being withdrawn. Retry only failures. */
    private static final class Handles {
        private final Deque<ExtensionPoint.Prepared> pending = new ArrayDeque<>();
        void push(ExtensionPoint.Prepared handle) { pending.push(Objects.requireNonNull(handle, "Missing extension handle")); }
        void close() {
            Throwable failure = null;
            for (var entries = pending.iterator(); entries.hasNext();) {
                try {
                    entries.next().close();
                    entries.remove();
                } catch (RuntimeException | Error problem) {
                    if (failure == null) failure = problem;
                    else if (failure != problem) failure.addSuppressed(problem);
                }
            }
            if (failure instanceof Error error) throw error;
            if (failure instanceof RuntimeException error) throw error;
        }
    }

    private final class Deployment {
        final PluginRelease release;
        final ArtifactStore.Inspected inspected;
        final Bundle main;
        final PluginSnapshot snapshot;
        final Map<String, PluginConfigurationRead> configuration;
        final PluginApplication application;
        final Handles handles = new Handles();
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
            for (var file : inspected.files().entrySet()) {
                var page = inspected.snapshot().pages().get(file.getKey().split("/")[0]);
                var digest = file.getKey().endsWith("/module") ? page.moduleDigest() : page.styleDigest();
                try (var in = main.getEntry(file.getValue()).openStream()) {
                    var bytes = ArtifactStore.read(in, ArtifactStore.MAX_ASSET);
                    require(ArtifactStore.digest(bytes).equals(digest), "Installed UI differs from approved artifact");
                    assets.put(file.getKey(), bytes);
                }
            }
            var source = inspected.snapshot();
            configuration = source.configurationReads();
            services = references();
            require(inspected.factory() == null || services.isEmpty(), "Ambiguous plugin services");
            application = inspected.factory() == null ? null :
                    inspected.factory().open(main.adapt(BundleWiring.class).getClassLoader(), source);
            if (application != null) handles.push(application::close);
            try {
                var handlers = application == null ? serviceHandlers() : application.handlers();
                require(handlers.keySet().equals(source.endpoints()), "Endpoint declaration mismatch");
                snapshot = new PluginSnapshot(source.pluginId(), source.displayName(), source.domain(),
                        source.declaration(), source.endpoints(), source.pages(), handlers);
                for (var plan : inspected.plans()) handles.push(plan.prepare(snapshot));
                require(healthy(), "Plugin not ready");
            } catch (RuntimeException | Error failure) {
                try { handles.close(); }
                catch (RuntimeException | Error cleanup) {
                    incomplete.put(release, handles);
                    if (failure != cleanup) failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }

        private Map<String, String> serviceHandlers() {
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
            return handlers;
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
                return (application == null || application.ready())
                        && bundles.stream().allMatch(b -> b.getState() == Bundle.ACTIVE) && services.equals(references());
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
                try {
                    handles.close();
                } finally {
                    calls.writeLock().unlock();
                }
            } catch (InterruptedException e) {
                throw failure("Interrupted waiting for plugin calls", e);
            }
        }
    }
}
