package com.abluepoint.summer.plugin.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Host-approved release. Never bind this type to an installation request. */
public record PluginRelease(String publisher, String pluginId, String version, Artifact main,
                            List<Artifact> support, Map<String, Artifact> shared) {
    public PluginRelease {
        check(publisher, "[a-zA-Z0-9][a-zA-Z0-9._-]{0,119}");
        check(pluginId, "[a-z][a-z0-9-]{2,119}");
        checkVersion(version);
        if (!version.equals(main.version())) throw new IllegalArgumentException("Main bundle version mismatch");
        support = support == null ? List.of() : List.copyOf(support);
        shared = shared == null ? Map.of() : Map.copyOf(shared);
        shared.keySet().forEach(id -> check(id, "[a-z][a-z0-9-]{0,119}"));
        var names = new java.util.HashSet<String>();
        for (Artifact artifact : artifacts(main, support, shared)) {
            if (!names.add(artifact.symbolicName())) throw new IllegalArgumentException("Duplicate bundle identity");
        }
    }

    public record Artifact(String symbolicName, String version, String sha256) {
        public Artifact {
            check(symbolicName, "[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)*");
            if (symbolicName.startsWith("org.apache.felix.") || symbolicName.startsWith("org.apache.karaf.")
                    || symbolicName.startsWith("org.osgi.")) throw new IllegalArgumentException("Reserved bundle identity");
            checkVersion(version);
            check(sha256, "[a-f0-9]{64}");
        }
        String canonical() { return symbolicName + " " + version + " " + sha256; }
    }

    public String featureName() { return "summer-plugin-" + pluginId; }

    /** Use the same numeric components and qualifier ordering as the bundle resolver. */
    public int compareVersionTo(String other) {
        return org.osgi.framework.Version.parseVersion(version)
                .compareTo(org.osgi.framework.Version.parseVersion(other));
    }

    public List<Artifact> artifacts() { return artifacts(main, support, shared); }

    private static List<Artifact> artifacts(Artifact main, List<Artifact> support, Map<String, Artifact> shared) {
        var artifacts = new java.util.ArrayList<Artifact>();
        artifacts.add(main);
        artifacts.addAll(support);
        artifacts.addAll(new TreeMap<>(shared).values());
        return List.copyOf(artifacts);
    }

    /** The support list is ordered. Shared features are keyed by their stable, sorted IDs. */
    public String canonical() {
        var text = new StringBuilder("summer-release-v1 ").append(publisher).append(' ')
                .append(featureName()).append(' ').append(version).append("\nmain ").append(main.canonical()).append('\n');
        support.forEach(a -> text.append("support ").append(a.canonical()).append('\n'));
        new TreeMap<>(shared).forEach((id, a) ->
                text.append("shared ").append(id).append(' ').append(a.canonical()).append('\n'));
        return text.toString();
    }

    /** Decode an immutable release for display. This does not approve it for execution. */
    public static PluginRelease fromCanonical(String manifest) {
        String[] lines = manifest.split("\\n");
        if (lines.length < 2) throw new IllegalArgumentException("Missing release manifest");
        String[] header = lines[0].split(" ");
        if (header.length != 4 || !header[0].equals("summer-release-v1") || !header[2].startsWith("summer-plugin-"))
            throw new IllegalArgumentException("Invalid release header");
        var support = new ArrayList<Artifact>();
        var shared = new TreeMap<String, Artifact>();
        Artifact main = null;
        for (int i = 1; i < lines.length; i++) {
            var fields = lines[i].split(" ");
            int offset = lines[i].startsWith("shared ") ? 2 : 1;
            if (fields.length != offset + 3) throw new IllegalArgumentException("Invalid release entry");
            var artifact = new Artifact(fields[offset], fields[offset + 1], fields[offset + 2]);
            switch (fields[0]) {
                case "main" -> main = artifact;
                case "support" -> support.add(artifact);
                case "shared" -> shared.put(fields[1], artifact);
                default -> throw new IllegalArgumentException("Unknown release entry");
            }
        }
        if (main == null) throw new IllegalArgumentException("Missing main bundle");
        var release = new PluginRelease(header[1], header[2].substring("summer-plugin-".length()),
                header[3], main, support, shared);
        if (!manifest.equals(release.canonical())) throw new IllegalArgumentException("Noncanonical release");
        return release;
    }

    public String artifactDigest() {
        try {
            byte[] bytes = canonical().getBytes(StandardCharsets.UTF_8);
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void checkVersion(String value) {
        check(value, "(0|[1-9][0-9]{0,8})(\\.(0|[1-9][0-9]{0,8})){2}(\\.[A-Za-z0-9_-]+)?");
        if (value.length() > 40) throw new IllegalArgumentException("Version is too long");
    }

    private static void check(String value, String pattern) {
        if (value == null || !value.matches(pattern)) throw new IllegalArgumentException("Invalid release metadata");
    }
}
