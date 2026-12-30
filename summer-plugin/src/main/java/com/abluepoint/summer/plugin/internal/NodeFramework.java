package com.abluepoint.summer.plugin.internal;

import com.abluepoint.summer.plugin.api.PluginApplication;
import com.abluepoint.summer.plugin.spi.PluginEndpoint;
import org.osgi.framework.Bundle;
import org.osgi.framework.Constants;
import org.osgi.framework.FrameworkEvent;
import org.osgi.framework.launch.Framework;
import org.osgi.util.tracker.ServiceTracker;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

final class NodeFramework implements AutoCloseable {
    private final Map<String, String> properties = new HashMap<>();
    private final long timeout;
    private final Path directory;
    private Framework framework;
    private ServiceTracker<PluginEndpoint, PluginEndpoint> endpoints;
    private FeatureProvisioner features;
    private ArtifactStore store;

    private java.net.URL schema;

    NodeFramework(Path work, Path source, long timeout,
                  java.util.function.Consumer<java.net.URLStreamHandlerFactory> handlers,
                  PluginApplication.Factory applications, ExtensionRegistry registry) throws Exception {
        this.timeout = timeout;
        if (timeout <= 0) throw new IllegalArgumentException("Positive plugin timeout required");
        directory = Files.createTempDirectory(Files.createDirectories(work).toRealPath(), "node-");
        try {
            store = new ArtifactStore(source, directory.resolve("artifacts"), directory.getParent().resolve("uploads"),
                    applications, registry);
            String extra = applications == null ? "" : "," + String.join(",", new TreeSet<>(applications.imports()));
            claimProperties();
            var config = Map.of(
                    Constants.FRAMEWORK_STORAGE, directory.resolve("felix").toString(),
                    Constants.FRAMEWORK_BUNDLE_PARENT, Constants.FRAMEWORK_BUNDLE_PARENT_FRAMEWORK,
                    Constants.FRAMEWORK_BEGINNING_STARTLEVEL, "100",
                    "felix.service.urlhandlers", Boolean.toString(handlers == null),
                    Constants.FRAMEWORK_SYSTEMPACKAGES_EXTRA, ArtifactStore.SPI + ";version=1.0.0,"
                            + "org.slf4j;version=2.0.0,jakarta.xml.bind;version=4.0.0,"
                            + "jakarta.xml.bind.annotation;version=4.0.0,org.apache.felix.cm.json.io;version=1.0.0" + extra);
            framework = new org.apache.felix.framework.FrameworkFactory().newFramework(config);
            framework.start();
            var context = framework.getBundleContext();
            bootstrap("org.apache.felix.configadmin");
            var cm = new ServiceTracker<>(context, "org.osgi.service.cm.ConfigurationAdmin", null);
            try {
                cm.open();
                if (cm.waitForService(timeout) == null) throw new IllegalStateException("ConfigurationAdmin startup timeout");
            } finally { cm.close(); }
            var core = bootstrap("org.apache.karaf.features.core");
            if (handlers != null) {
                schema = Objects.requireNonNull(core.getResource(SchemaHandler.XSD));
                SchemaHandler.bind(handlers, schema);
            }
            features = new FeatureProvisioner(context, core, directory.resolve("repositories"), store, timeout);
            endpoints = new ServiceTracker<>(context, PluginEndpoint.class, null);
            endpoints.open();
        } catch (Exception | LinkageError failure) {
            try { close(); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private void claimProperties() throws Exception {
        var wanted = Map.of("karaf.home", directory.toString(), "karaf.base", directory.toString(),
                "karaf.etc", Files.createDirectory(directory.resolve("etc")).toString(),
                "karaf.data", Files.createDirectory(directory.resolve("data")).toString());
        synchronized (System.getProperties()) {
            if (wanted.keySet().stream().anyMatch(key -> System.getProperty(key) != null))
                throw new IllegalStateException("A Karaf runtime already owns this JVM");
            wanted.forEach((key, value) -> { System.setProperty(key, value); properties.put(key, value); });
        }
    }

    private Bundle bootstrap(String name) throws Exception {
        String resource = "/META-INF/summer/osgi/" + name + ".jar";
        Path file = directory.resolve(name + ".jar");
        try (var input = Objects.requireNonNull(getClass().getResourceAsStream(resource), resource)) {
            Files.copy(input, file);
        }
        var bundle = framework.getBundleContext().installBundle(file.toUri().toString());
        bundle.start();
        return bundle;
    }

    FeatureProvisioner features() { return features; }
    ArtifactStore store() { return store; }
    ServiceTracker<PluginEndpoint, PluginEndpoint> endpoints() { return endpoints; }

    List<Bundle> bundles() {
        return Arrays.stream(framework.getBundleContext().getBundles()).filter(b -> b.getBundleId() != 0
                && !b.getSymbolicName().equals("org.apache.felix.configadmin")
                && !b.getSymbolicName().equals("org.apache.karaf.features.core")).toList();
    }

    @Override public void close() throws Exception {
        if (schema != null) SchemaHandler.release(schema);
        if (endpoints != null) endpoints.close();
        if (features != null) features.close();
        if (framework != null) {
            framework.stop();
            if (framework.waitForStop(timeout).getType() == FrameworkEvent.WAIT_TIMEDOUT)
                throw new IllegalStateException("Felix shutdown timeout");
        }
        synchronized (System.getProperties()) {
            properties.forEach((key, value) -> System.getProperties().remove(key, value));
        }
        try (var files = Files.walk(directory)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
        }
    }
}
