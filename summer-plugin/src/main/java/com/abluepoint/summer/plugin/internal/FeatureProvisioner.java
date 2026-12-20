package com.abluepoint.summer.plugin.internal;

import com.abluepoint.summer.plugin.api.PluginRelease;
import com.abluepoint.summer.plugin.api.PluginRelease.Artifact;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.util.tracker.ServiceTracker;

import javax.xml.XMLConstants;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** All operations run under the owning runtime's lifecycle lock. */
final class FeatureProvisioner implements AutoCloseable {
    private static final String API = "org.apache.karaf.features.FeaturesService";
    private final ServiceTracker<Object, Object> services;
    private final Class<?> api;
    private final Bundle core;
    private final Path directory;
    private final ArtifactStore store;
    private final Schema schema;
    private final Set<URI> registered = new HashSet<>();
    private final Map<PluginRelease, Set<URI>> roots = new HashMap<>();

    FeatureProvisioner(BundleContext context, Bundle core, Path directory, ArtifactStore store, long timeout)
            throws Exception {
        this.directory = Files.createDirectory(directory);
        this.store = store;
        this.core = core;
        api = core.loadClass(API);
        var factory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        try (var input = core.getEntry(SchemaHandler.XSD).openStream()) {
            schema = factory.newSchema(new StreamSource(input));
        }
        services = new ServiceTracker<>(context, API, null);
        services.open();
        if (services.waitForService(timeout) == null) throw new IllegalStateException("FeaturesService startup timeout");
    }

    void install(PluginRelease release) throws Exception {
        var repos = new LinkedHashSet<URI>();
        for (var dep : new TreeMap<>(release.shared()).entrySet()) {
            var artifact = dep.getValue();
            repos.add(repository("summer-shared-" + dep.getKey(), artifact.version(), Map.of(), List.of(artifact)));
        }
        var root = new ArrayList<>(release.support());
        root.add(release.main());
        repos.add(repository(release.featureName(), release.version(), release.shared(), root));
        roots.put(release, repos);
        for (URI uri : repos) {
            if (registered.add(uri)) call("addRepository", URI.class, boolean.class, uri, false);
        }
        call("installFeature", String.class, String.class, release.featureName(), release.version());
    }

    void uninstall(PluginRelease release) throws Exception {
        if (!roots.containsKey(release)) return;
        var feature = call("getFeature", String.class, String.class, release.featureName(), release.version());
        if (feature != null && (boolean) invoke("isInstalled", new Class<?>[]{core.loadClass("org.apache.karaf.features.Feature")}, feature)) {
            call("uninstallFeature", String.class, String.class, release.featureName(), release.version());
        }
        var remaining = new HashSet<URI>();
        roots.forEach((key, repos) -> { if (!key.equals(release)) remaining.addAll(repos); });
        for (URI uri : new ArrayList<>(roots.get(release)).reversed()) {
            if (!remaining.contains(uri) && registered.contains(uri)) {
                call("removeRepository", URI.class, boolean.class, uri, false);
                registered.remove(uri);
            }
        }
        roots.remove(release);
    }

    private URI repository(String name, String version, Map<String, Artifact> dependencies,
                           List<Artifact> bundles) throws Exception {
        var output = new StringWriter();
        var xml = XMLOutputFactory.newFactory().createXMLStreamWriter(output);
        xml.writeStartElement("features");
        xml.writeDefaultNamespace("http://karaf.apache.org/xmlns/features/v1.6.0");
        xml.writeAttribute("name", name + "-" + version);
        xml.writeStartElement("feature");
        xml.writeAttribute("name", name);
        xml.writeAttribute("version", version);
        for (var dep : new TreeMap<>(dependencies).entrySet()) {
            String v = dep.getValue().version();
            xml.writeStartElement("feature");
            xml.writeAttribute("version", "[" + v + "," + v + "]");
            xml.writeCharacters("summer-shared-" + dep.getKey());
            xml.writeEndElement();
        }
        for (Artifact artifact : bundles) {
            xml.writeStartElement("bundle");
            xml.writeCharacters(store.file(artifact).toUri().toASCIIString());
            xml.writeEndElement();
        }
        xml.writeEndElement();
        xml.writeEndElement();
        xml.close();
        String content = output.toString();
        // Karaf 4.5.0's validateRepository throws UnsupportedOperationException.
        schema.newValidator().validate(new StreamSource(new StringReader(content)));
        Path file = directory.resolve(ArtifactStore.digest(content.getBytes(java.nio.charset.StandardCharsets.UTF_8)) + ".xml");
        if (!Files.exists(file)) Files.writeString(file, content, java.nio.file.StandardOpenOption.CREATE_NEW);
        else ArtifactStore.require(Files.readString(file).equals(content), "Repository changed");
        return file.toUri();
    }

    private Object call(String method, Class<?> first, Class<?> second, Object a, Object b) throws Exception {
        return invoke(method, new Class<?>[]{first, second}, a, b);
    }

    // The interface is loaded from the installed bundle, not the boot classpath.
    private Object invoke(String method, Class<?>[] types, Object... args) throws Exception {
        var ref = services.getServiceReference();
        if (ref == null || ref.getBundle() != core) throw new IllegalStateException("FeaturesService unavailable");
        try {
            return api.getMethod(method, types).invoke(services.getService(ref), args);
        } catch (InvocationTargetException ex) {
            throw new IllegalStateException("Karaf " + method + " failed", ex.getCause());
        }
    }

    @Override public void close() { services.close(); }
}
