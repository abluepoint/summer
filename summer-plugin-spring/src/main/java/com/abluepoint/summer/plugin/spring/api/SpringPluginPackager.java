package com.abluepoint.summer.plugin.spring.api;

import com.abluepoint.summer.plugin.spring.internal.ControllerMappings;
import com.abluepoint.summer.plugin.api.PluginDataResource;
import com.abluepoint.summer.plugin.api.PluginConfigurationRead;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Developer-side compiler. Never load upload classes in order to preview an untrusted JAR. */
public final class SpringPluginPackager {
    private SpringPluginPackager() {}

    public static byte[] generate(byte[] source, Collection<Class<?>> classes) {
        var mapper = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
        var doc = (ObjectNode) mapper.readTree(source);
        var extensions = doc.withObjectProperty("extensions");
        if (extensions.has("summer.http.endpoint@1") || doc.has("backend") || doc.has("components"))
            throw new IllegalArgumentException("Spring components and HTTP declarations are generated from Java");
        var components = classes.stream().filter(ControllerMappings::component)
                .sorted(Comparator.comparing(Class::getName)).toList();
        var routes = new ControllerMappings().routes(components, extensions.has("summer.task.handler@1"));
        doc.put("backend", SpringPluginFactory.TYPE);
        doc.set("components", mapper.valueToTree(components.stream().map(Class::getName).toList()));
        extensions.set("summer.http.endpoint@1",
                mapper.valueToTree(routes.stream().map(ControllerMappings.Route::declaration).toList()));
        var json = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(doc);
        com.abluepoint.summer.plugin.api.PluginTaskDefinition.parse(json);
        PluginDataResource.parse(json);
        PluginConfigurationRead.parse(json);
        return json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Arguments are the compiled classes directory, source JSON, output JSON and optional import manifest. */
    public static void main(String[] args) throws Exception {
        if (args.length != 3 && args.length != 4)
            throw new IllegalArgumentException("Expected classesDirectory sourceJson outputJson [importsManifest]");
        Path root = Path.of(args[0]), source = Path.of(args[1]), output = Path.of(args[2]);
        try (var loader = new URLClassLoader(new URL[]{root.toUri().toURL()}, SpringPluginPackager.class.getClassLoader());
             var files = Files.walk(root)) {
            var classes = new ArrayList<Class<?>>();
            for (Path file : files.filter(p -> p.toString().endsWith(".class")).toList()) {
                String name = root.relativize(file).toString().replace(java.io.File.separatorChar, '.');
                if (name.equals("module-info.class") || name.endsWith("package-info.class")) continue;
                var type = Class.forName(name.substring(0, name.length() - 6), false, loader);
                if (type.getClassLoader() != loader) throw new IllegalArgumentException("Duplicate host class: " + name);
                classes.add(type);
            }
            var content = generate(Files.readAllBytes(source), classes);
            Files.createDirectories(output.getParent());
            Files.write(output, content);
            if (args.length == 4) {
                var manifest = new java.util.jar.Manifest();
                var headers = manifest.getMainAttributes();
                headers.putValue("Manifest-Version", "1.0");
                boolean jdbc = !PluginDataResource.parse(new String(content, java.nio.charset.StandardCharsets.UTF_8)).isEmpty();
                headers.putValue("Import-Package", SpringPluginFactory.bundleImports(jdbc));
                try (var out = Files.newOutputStream(Path.of(args[3]))) {
                    manifest.write(out);
                }
            }
        }
    }
}
