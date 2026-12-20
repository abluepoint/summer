package com.abluepoint.summer.plugin.internal;

import com.abluepoint.summer.plugin.api.PluginRelease;
import com.abluepoint.summer.plugin.api.PluginRelease.Artifact;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spi.PluginEndpoint;
import org.apache.felix.framework.util.manifestparser.ManifestParser;
import org.osgi.framework.Constants;
import org.osgi.framework.Version;
import org.osgi.framework.VersionRange;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.DeserializationFeature;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

final class ArtifactStore {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    static final String DECLARATION = "META-INF/summer-plugin.json";
    static final String SPI = PluginEndpoint.class.getPackageName();
    static final int MAX_ASSET = 8 * 1024 * 1024;
    private final Path store;
    private final Path cache;

    ArtifactStore(Path store, Path cache) throws IOException {
        this.store = store.toRealPath();
        this.cache = Files.createDirectory(cache);
    }

    record Inspected(PluginSnapshot snapshot, Map<String, String> files, Map<String, Artifact> exports) {}

    Inspected inspect(PluginRelease release) throws Exception {
        var exports = new HashMap<String, Artifact>();
        var imports = new HashSet<String>();
        var files = new HashMap<String, String>();
        PluginSnapshot snapshot = null;
        for (Artifact artifact : release.artifacts()) {
            stage(artifact);
            try (var jar = new JarFile(file(artifact).toFile())) {
                boolean main = release.main().equals(artifact);
                validateEntries(jar, main);
                var headers = jar.getManifest().getMainAttributes();
                String name = headers.getValue(Constants.BUNDLE_SYMBOLICNAME);
                require(name != null && artifact.symbolicName().equals(name.split(";", 2)[0].trim())
                        && artifact.version().equals(headers.getValue(Constants.BUNDLE_VERSION))
                        && "2".equals(headers.getValue(Constants.BUNDLE_MANIFESTVERSION)), "Bundle identity mismatch");
                require(headers.getValue(Constants.DYNAMICIMPORT_PACKAGE) == null
                        && headers.getValue(Constants.FRAGMENT_HOST) == null
                        && headers.getValue(Constants.REQUIRE_BUNDLE) == null, "Unsupported class loading directive");
                String importsHeader = headers.getValue(Constants.IMPORT_PACKAGE);
                imports.addAll(packages(importsHeader));
                for (String pkg : packages(headers.getValue(Constants.EXPORT_PACKAGE))) {
                    require(!pkg.startsWith("com.abluepoint.summer.") && !pkg.startsWith("org.osgi.")
                            && exports.put(pkg, artifact) == null, "Conflicting or reserved package export");
                }
                if (main) {
                    snapshot = declaration(jar, release, files);
                    if (!snapshot.endpoints().isEmpty()) verifySpi(importsHeader, snapshot);
                }
            }
        }
        for (String pkg : imports) {
            require(pkg.startsWith("java.") || pkg.equals(SPI) || pkg.startsWith("org.osgi.framework")
                    || pkg.equals("org.slf4j") || exports.containsKey(pkg), "Undeclared package provider: " + pkg);
        }
        return new Inspected(snapshot, Map.copyOf(files), Map.copyOf(exports));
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

    private void stage(Artifact artifact) throws Exception {
        var target = file(artifact);
        var source = store.resolve(target.getFileName());
        require(Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS) && source.toRealPath().getParent().equals(store)
                && Files.size(source) <= 128L * 1024 * 1024, "Missing or invalid approved artifact");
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

    private static String digest(Path file) throws Exception {
        var md = MessageDigest.getInstance("SHA-256");
        try (var in = Files.newInputStream(file)) {
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) != -1;) md.update(buf, 0, n);
        }
        return HexFormat.of().formatHex(md.digest());
    }

    static String digest(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static void validateEntries(JarFile jar, boolean main) throws IOException {
        require(jar.getManifest() != null, "Bundle manifest missing");
        var names = new HashSet<String>();
        long total = 0;
        for (var e : Collections.list(jar.entries())) {
            String path = e.getName();
            require(names.add(path) && !path.startsWith("/") && !path.contains("\\")
                    && !Arrays.asList(path.split("/")).contains(".."), "Invalid bundle entry");
            require(!path.contains(SPI.replace('.', '/') + "/") && !path.startsWith("org/osgi/"),
                    "Bundled SPI or OSGi API");
            require(main || !(path.equals(DECLARATION) || path.startsWith("db/migration/") || path.startsWith("ui/")),
                    "Only the main bundle can contribute resources");
            require(e.getSize() >= 0 && e.getSize() <= 128L * 1024 * 1024
                    && (total += e.getSize()) <= 256L * 1024 * 1024, "Bundle size limit");
        }
    }

    private static PluginSnapshot declaration(JarFile jar, PluginRelease release, Map<String, String> files)
            throws Exception {
        var doc = JSON.readTree(bytes(jar, DECLARATION, 256 * 1024));
        require(text(doc, "displayName").length() <= 200, "Plugin name too long");
        require(release.pluginId().equals(text(doc, "pluginId")), "Plugin identity mismatch");
        String domain = text(doc, "domain");
        require(Set.of("TENANT", "PLATFORM").contains(domain), "Invalid authorization domain");
        compatible(text(doc, "spiRange"));
        var extensions = doc.path("extensions");
        require(extensions.isObject() && Set.of("summer.http.endpoint@1", "summer.ui.menu@1")
                .containsAll(extensions.propertyNames()), "Unknown extension");
        var endpoints = new HashSet<String>();
        for (var endpoint : items(extensions, "summer.http.endpoint@1")) {
            require(endpoints.add(id(endpoint)), "Duplicate operation");
        }
        var pages = new HashMap<String, PluginSnapshot.Page>();
        for (var menu : items(extensions, "summer.ui.menu@1")) {
            compatible(text(doc, "uiSdkRange"));
            String id = id(menu);
            var page = menu.path("page");
            require("react-esm.v1".equals(text(page, "kind")), "Unsupported UI module");
            for (var op : items(page, "endpoints")) {
                require(op.isString() && endpoints.contains(op.asString()), "Undeclared UI operation");
            }
            var module = asset(jar, files, id, page, "module", ".mjs");
            var style = page.has("style") ? asset(jar, files, id, page, "style", ".css") : null;
            require(pages.put(id, new PluginSnapshot.Page(module, style)) == null, "Duplicate page");
        }
        require(!pages.isEmpty() || !endpoints.isEmpty(), "No plugin contributions");
        return new PluginSnapshot(release.pluginId(), text(doc, "displayName"), domain,
                JSON.writeValueAsString(doc), endpoints, pages, Map.of());
    }

    private static Iterable<JsonNode> items(JsonNode parent, String key) {
        if (!parent.has(key)) return List.of();
        var list = parent.get(key);
        require(list.isArray(), "Expected declaration list");
        return list;
    }

    private static void compatible(String range) {
        require(new VersionRange(range).includes(Version.valueOf("1.0.0")), "Incompatible plugin contract");
    }

    private static String text(JsonNode object, String field) {
        var value = object.path(field);
        require(value.isString() && !value.asString().isBlank(), "Missing declaration field: " + field);
        return value.asString();
    }

    private static String id(JsonNode node) {
        String id = text(node, "id");
        require(id.matches("[a-zA-Z][a-zA-Z0-9_-]{0,79}"), "Invalid contribution ID");
        return id;
    }

    private static String asset(JarFile jar, Map<String, String> files, String id, JsonNode page,
                                String key, String suffix) throws Exception {
        String path = text(page, key);
        require(path.matches("ui/([A-Za-z0-9_-]+/)*[A-Za-z0-9_-][A-Za-z0-9._-]*")
                && path.endsWith(suffix), "Invalid UI resource path");
        files.put(id + "/" + key, path);
        return digest(bytes(jar, path, MAX_ASSET));
    }

    private static byte[] bytes(JarFile jar, String name, int max) throws IOException {
        var entry = jar.getJarEntry(name);
        require(entry != null && !entry.isDirectory() && entry.getSize() <= max, "Missing or oversized resource");
        try (var in = jar.getInputStream(entry)) {
            return read(in, max);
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
