package com.abluepoint.summer.plugin.internal;

import com.abluepoint.summer.plugin.api.PluginApplication;
import com.abluepoint.summer.plugin.api.PluginRelease;
import com.abluepoint.summer.plugin.api.PluginRelease.Artifact;
import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.plugin.api.PluginRuntime.Upload;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spi.PluginAccess;
import org.apache.felix.framework.util.manifestparser.ManifestParser;
import org.osgi.framework.Constants;
import org.osgi.framework.Version;
import org.osgi.framework.VersionRange;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.DeserializationFeature;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

final class ArtifactStore {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    static final String DECLARATION = "META-INF/summer-plugin.json";
    static final String SPI = PluginAccess.class.getPackageName();
    static final int MAX_ASSET = 8 * 1024 * 1024;
    private final Path store;
    private final Path cache;
    private final Path uploads;
    private final PluginApplication.Factory applications;
    private final ExtensionRegistry registry;

    ArtifactStore(Path store, Path cache, Path uploads, PluginApplication.Factory applications,
                  ExtensionRegistry registry) throws IOException {
        this.registry = registry;
        this.store = store == null ? null : store.toRealPath();
        this.cache = Files.createDirectory(cache);
        this.uploads = uploads;
        this.applications = applications;
    }

    record Inspected(PluginSnapshot snapshot, Map<String, String> files, Map<String, Artifact> exports,
                     PluginApplication.Factory factory, List<ExtensionRegistry.Plan> plans) {}

    Upload inspectUpload(InputStream input) {
        try {
            Path temp = Files.createTempFile(cache, "upload-", ".tmp");
            boolean accepted = false;
            try {
                var sha = MessageDigest.getInstance("SHA-256");
                try (var out = Files.newOutputStream(temp)) {
                    byte[] buffer = new byte[8192];
                    long total = 0;
                    for (int n; (n = input.read(buffer)) != -1;) {
                        require((total += n) <= PluginRuntime.MAX_UPLOAD_BYTES, "Upload size limit");
                        sha.update(buffer, 0, n);
                        out.write(buffer, 0, n);
                    }
                }
                Upload upload = describe(temp, HexFormat.of().formatHex(sha.digest()));
                accepted = true;
                return upload;
            } finally {
                if (!accepted) Files.deleteIfExists(temp);
            }
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("Cannot store plugin upload", e);
        }
    }

    private Upload describe(Path file, String digest) {
        // Never resolve classes, activate a bundle, extract entries or verify a user-provided signer here.
        try (var jar = new JarFile(file.toFile(), false)) {
            require(jar.size() <= 65536, "Bundle entry limit");
            validateEntries(jar, true);
            var manifest = new Manifest(new ByteArrayInputStream(bytes(jar, JarFile.MANIFEST_NAME, 256 * 1024)));
            var headers = manifest.getMainAttributes();
            validateLoading(headers);
            String name = headers.getValue(Constants.BUNDLE_SYMBOLICNAME);
            require(name != null && name.length() <= 1024 && "2".equals(headers.getValue(Constants.BUNDLE_MANIFESTVERSION)),
                    "Missing bundle identity");
            var main = new Artifact(name.split(";", 2)[0].trim(), headers.getValue(Constants.BUNDLE_VERSION), digest);
            var snapshot = declaration(jar, new HashMap<>()).snapshot();
            backend(headers, snapshot);
            String vendor = headers.getValue(Constants.BUNDLE_VENDOR);
            String publisher = vendor != null && vendor.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,119}") ? vendor : "local";
            var release = new PluginRelease(publisher, snapshot.pluginId(), main.version(), main, List.of(), Map.of());
            return new Pending(file, snapshot, release, headers.getValue(Constants.BUNDLE_NAME), vendor,
                    headers.getValue(Constants.BUNDLE_DESCRIPTION));
        } catch (Exception invalid) {
            throw new IllegalArgumentException("Invalid plugin bundle", invalid);
        }
    }

    private final class Pending implements Upload {
        private final Path file;
        private final PluginSnapshot snapshot;
        private final PluginRelease release;
        private final String name, vendor, description;
        private boolean closed;

        Pending(Path file, PluginSnapshot snapshot, PluginRelease release, String name, String vendor, String description) {
            this.file = file;
            this.snapshot = snapshot;
            this.release = release;
            this.name = name;
            this.vendor = vendor;
            this.description = description;
        }
        public PluginSnapshot snapshot() { return snapshot; }
        public PluginRelease release() { return release; }
        public String name() { return name; }
        public String vendor() { return vendor; }
        public String description() { return description; }

        @Override public synchronized void retain() {
            require(!closed, "Package preview expired");
            try {
                require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && digest(file).equals(main().sha256()),
                        "Upload changed after preview");
                ArtifactStore.this.retain(file, main());
            } catch (IOException | NoSuchAlgorithmException failed) {
                throw new IllegalStateException("Cannot retain uploaded package", failed);
            }
        }

        @Override public synchronized void close() {
            closed = true;
            try { Files.deleteIfExists(file); }
            catch (IOException failed) { throw new IllegalStateException("Cannot release package preview", failed); }
        }
    }

    private static void validateLoading(java.util.jar.Attributes headers) {
        require(headers.getValue(Constants.BUNDLE_ACTIVATOR) == null, "Bundle activators are not supported");
        require(headers.getValue(Constants.DYNAMICIMPORT_PACKAGE) == null
                && headers.getValue(Constants.FRAGMENT_HOST) == null
                && headers.getValue(Constants.REQUIRE_BUNDLE) == null, "Unsupported class loading directive");
    }

    private void retain(Path temp, Artifact main) throws IOException {
        String name = main.sha256() + ".jar";
        if (store != null && !Files.notExists(store.resolve(name), LinkOption.NOFOLLOW_LINKS)) return;
        Files.createDirectories(uploads);
        if (!Files.isDirectory(uploads, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid upload directory");
        try {
            // Same filesystem as the temporary file. Publish complete content without replacing an existing file.
            Files.createLink(uploads.resolve(name), temp);
        } catch (java.nio.file.FileAlreadyExistsException exists) {
            // Idempotent uploads. As for the read-only store, stage() rechecks the bytes on every installation.
        }
    }

    Inspected inspect(PluginRelease release) throws Exception {
        var exports = new HashMap<String, Artifact>();
        var imports = new HashSet<String>();
        var files = new HashMap<String, String>();
        ExtensionRegistry.Checked checked = null;
        PluginApplication.Factory factory = null;
        for (Artifact artifact : release.artifacts()) {
            boolean main = release.main().equals(artifact);
            stage(artifact, main);
            try (var jar = new JarFile(file(artifact).toFile())) {
                validateEntries(jar, main);
                require(jar.getManifest() != null, "Bundle manifest missing");
                var headers = jar.getManifest().getMainAttributes();
                String name = headers.getValue(Constants.BUNDLE_SYMBOLICNAME);
                require(name != null && artifact.symbolicName().equals(name.split(";", 2)[0].trim())
                        && artifact.version().equals(headers.getValue(Constants.BUNDLE_VERSION))
                        && "2".equals(headers.getValue(Constants.BUNDLE_MANIFESTVERSION)), "Bundle identity mismatch");
                validateLoading(headers);
                String importsHeader = headers.getValue(Constants.IMPORT_PACKAGE);
                if (main) {
                    checked = declaration(jar, files);
                    var snapshot = checked.snapshot();
                    require(release.pluginId().equals(snapshot.pluginId()), "Plugin identity mismatch");
                    factory = backend(headers, snapshot);
                }
                for (String pkg : packages(importsHeader)) {
                    if (main && factory != null && factory.imports().contains(pkg)) continue;
                    imports.add(pkg);
                }
                for (String pkg : packages(headers.getValue(Constants.EXPORT_PACKAGE))) {
                    require(!pkg.startsWith("com.abluepoint.summer.") && !pkg.startsWith("org.osgi.")
                            && !pkg.startsWith("org.springframework.")
                            && exports.put(pkg, artifact) == null, "Conflicting or reserved package export");
                }
            }
        }
        for (String pkg : imports) {
            require(pkg.startsWith("java.") || pkg.equals(SPI) || pkg.startsWith("org.osgi.framework")
                    || pkg.equals("org.slf4j") || exports.containsKey(pkg), "Undeclared package provider: " + pkg);
        }
        return new Inspected(checked.snapshot(), Map.copyOf(files), Map.copyOf(exports), factory, checked.plans());
    }

    private PluginApplication.Factory backend(java.util.jar.Attributes headers, PluginSnapshot snapshot) {
        var type = JSON.readTree(snapshot.declaration()).get("backend");
        String imports = headers.getValue(Constants.IMPORT_PACKAGE);
        if (type == null) {
            require(snapshot.endpoints().isEmpty(), "HTTP operations require a Spring MVC backend");
            return null;
        }
        require(applications != null && type.isString() && "spring-mvc".equals(type.asString())
                && applications.type().equals(type.asString()),
                "Unsupported plugin backend");
        if (packages(imports).contains(SPI)) verifySpi(imports, snapshot);
        return applications;
    }

    private static void verifySpi(String header, PluginSnapshot snapshot) {
        VersionRange expected = new VersionRange(text(JSON.readTree(snapshot.declaration()), "spiRange"));
        if (header != null) {
            for (String clause : ManifestParser.parseDelimitedString(header, ",")) {
                var parts = ManifestParser.parseDelimitedString(clause, ";");
                if (!parts.contains(SPI)) continue;
                for (String part : parts) {
                    if (part.startsWith("version=")) {
                        var range = new VersionRange(part.substring(8).replace("\"", ""));
                        require(expected.equals(range), "Declared SPI range differs from Import-Package");
                        return;
                    }
                }
            }
        }
        throw new IllegalArgumentException("Missing versioned SPI import");
    }

    private static List<String> packages(String header) {
        if (header == null) return List.of();
        var result = new ArrayList<String>();
        for (String clause : ManifestParser.parseDelimitedString(header, ",")) {
            for (String token : ManifestParser.parseDelimitedString(clause, ";")) {
                if (token.contains("=")) break;
                result.add(token);
            }
        }
        return result;
    }

    Path file(Artifact artifact) { return cache.resolve(artifact.sha256() + ".jar"); }

    private void stage(Artifact artifact, boolean main) throws Exception {
        var target = file(artifact);
        var root = main && (store == null || Files.notExists(store.resolve(target.getFileName()), LinkOption.NOFOLLOW_LINKS))
                ? uploads : store;
        require(root != null, "Missing bundle store");
        var source = root.resolve(target.getFileName());
        require(Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS) && source.toRealPath().getParent().equals(root)
                && Files.size(source) <= 128L * 1024 * 1024, "Missing or invalid installed artifact");
        var temp = Files.createTempFile(cache, "staging-", ".tmp");
        try {
            try (var in = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS)) {
                Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            }
            require(digest(temp).equals(artifact.sha256()), "Artifact digest mismatch");
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                require(Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                        && digest(target).equals(artifact.sha256()), "Corrupt local artifact");
            } else {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String digest(Path file) throws IOException, NoSuchAlgorithmException {
        var md = MessageDigest.getInstance("SHA-256");
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) != -1;) md.update(buf, 0, n);
        }
        return HexFormat.of().formatHex(md.digest());
    }

    static String digest(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static void validateEntries(JarFile jar, boolean main) throws IOException {
        var names = new HashSet<String>();
        long total = 0;
        for (var e : Collections.list(jar.entries())) {
            String path = e.getName();
            require(names.add(path) && !path.startsWith("/") && !path.contains("\\")
                    && !Arrays.asList(path.split("/")).contains(".."), "Invalid bundle entry");
            require(!path.contains(SPI.replace('.', '/') + "/") && !path.startsWith("org/osgi/")
                    && !path.contains("org/springframework/") && !path.contains("com/abluepoint/summer/mvc/"),
                    "Bundled host API");
            require(main || !(path.equals(DECLARATION) || path.startsWith("db/migration/") || path.startsWith("ui/")),
                    "Only the main bundle can contribute resources");
            require(e.getSize() >= 0 && e.getSize() <= 128L * 1024 * 1024
                    && (total += e.getSize()) <= 256L * 1024 * 1024, "Bundle size limit");
        }
    }

    private ExtensionRegistry.Checked declaration(JarFile jar, Map<String, String> files)
            throws Exception {
        JsonNode doc;
        try {
            doc = JSON.readTree(bytes(jar, DECLARATION, 256 * 1024));
        } catch (tools.jackson.core.JacksonException invalid) {
            throw new IllegalArgumentException("Invalid plugin declaration JSON", invalid);
        }
        require(text(doc, "displayName").length() <= 200, "Plugin name too long");
        String pluginId = text(doc, "pluginId");
        require(pluginId.matches("[a-z][a-z0-9-]{2,119}"), "Invalid plugin ID");
        String domain = text(doc, "domain");
        require(Set.of("TENANT", "PLATFORM").contains(domain), "Invalid authorization domain");
        compatible(text(doc, "spiRange"));
        var digests = new HashMap<String, String>();
        return registry.check(doc, JSON.writeValueAsString(doc),
                (id, page, field, suffix) -> asset(jar, files, digests, id, page, field, suffix));
    }

    static void compatible(String range) {
        require(new VersionRange(range).includes(Version.valueOf("1.0.0")), "Incompatible plugin contract");
    }

    static String text(JsonNode object, String field) {
        var value = object.path(field);
        require(value.isString() && !value.asString().isBlank(), "Missing declaration field: " + field);
        return value.asString();
    }

    private static String asset(JarFile jar, Map<String, String> files, Map<String, String> digests, String id, JsonNode page,
                                String key, String suffix) throws Exception {
        String path = text(page, key);
        require(path.length() <= 1024 && path.matches("ui/([A-Za-z0-9_-]+/)*[A-Za-z0-9_-][A-Za-z0-9._-]*")
                && path.endsWith(suffix), "Invalid UI resource path");
        files.put(id + "/" + key, path);
        if (!digests.containsKey(path)) digests.put(path, digest(bytes(jar, path, MAX_ASSET)));
        return digests.get(path);
    }

    private static byte[] bytes(JarFile jar, String name, int max) throws IOException {
        var entry = jar.getJarEntry(name);
        require(entry != null && !entry.isDirectory() && entry.getSize() > 0 && entry.getSize() <= max,
                "Missing or oversized resource");
        try (var in = jar.getInputStream(entry)) {
            byte[] content = read(in, (int) entry.getSize());
            require(content.length == entry.getSize(), "Resource size mismatch");
            return content;
        }
    }

    static byte[] read(InputStream in, int max) throws IOException {
        var bytes = in.readNBytes(max + 1);
        require(bytes.length > 0 && bytes.length <= max, "Invalid resource size");
        return bytes;
    }

    static void require(boolean ok, String problem) {
        if (!ok) throw new IllegalArgumentException(problem);
    }
}
