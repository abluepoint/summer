package com.abluepoint.summer.verification;

import com.abluepoint.summer.plugin.api.*;
import com.abluepoint.summer.plugin.spi.*;
import com.abluepoint.summer.plugin.spring.api.SpringPluginFactory;
import com.abluepoint.summer.plugin.spring.api.SpringPluginPackager;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.jar.*;

/** Executed with only the actual management bootJar and test classes (no Gradle test libraries). */
public final class PluginBootCheck {
    public static void main(String[] args) throws Exception {
        org.apache.catalina.webresources.TomcatURLStreamHandlerFactory.register();
        var root = Files.createTempDirectory("summer-plugin-boot-");
        try (var runtime = PluginRuntime.open(root, root.resolve("work"), Duration.ofSeconds(12),
                org.apache.catalina.webresources.TomcatURLStreamHandlerFactory.getInstance()::addUserFactory, new SpringPluginFactory(null))) {
            var release = fixture(root, "1.0.0");
            var revision = new PluginRuntime.Revision(release.pluginId(), release.artifactDigest(), 1);
            runtime.prepare(release);
            runtime.activate(revision);
            var result = runtime.invoke(revision, "echo", new PluginRequest("probe", Map.of()), id -> Map.of("id", id));
            if (!"probe".equals(result.values().get("request"))) throw new AssertionError("Spring MVC dispatch failed");
            if (runtime.asset(revision, "demo", PluginRuntime.Asset.MODULE).length == 0)
                throw new AssertionError("Page module missing");
            runtime.release(release);
            if (!runtime.installedBundles().isEmpty()) throw new AssertionError("Bundle leaked");
            if (args.length == 1) {
                var output = Files.createDirectories(Path.of(args[0]));
                var demo = fixture(output, "1.0.0");
                if (!release.equals(demo)) throw new AssertionError("Non-reproducible plugin");
                Files.writeString(output.resolve("registration.json"), """
                        {"pluginId":"echo-demo","version":"1.0.0","artifactDigest":"%s"}
                        """.formatted(demo.artifactDigest()));
            }
            System.out.println("Summer bootJar: Felix, Features Core, Spring MVC, page and release passed");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    public static PluginRelease fixture(Path store, String version) throws Exception {
        var manifest = new Manifest();
        var headers = manifest.getMainAttributes();
        headers.putValue("Manifest-Version", "1.0");
        headers.putValue("Bundle-ManifestVersion", "2");
        headers.putValue("Bundle-SymbolicName", "example.echo");
        headers.putValue("Bundle-Version", version);
        headers.putValue("Bundle-Vendor", "test");
        headers.putValue("Import-Package", SpringPluginFactory.bundleImports());
        var bytes = new ByteArrayOutputStream();
        try (var jar = new JarOutputStream(bytes)) {
            var header = new ByteArrayOutputStream();
            manifest.write(header);
            add(jar, "META-INF/MANIFEST.MF", header.toByteArray());
            String name = DemoController.class.getName().replace('.', '/') + ".class";
            try (var input = DemoController.class.getResourceAsStream("/" + name)) {
                add(jar, name, Objects.requireNonNull(input).readAllBytes());
            }
            add(jar, "META-INF/summer-plugin.json", SpringPluginPackager.generate("""
                    {"pluginId":"echo-demo","displayName":"Echo","domain":"TENANT","spiRange":"[1,2)",
                     "uiSdkRange":"[1,2)","extensions":{
                     "summer.ui.menu@1":[{"id":"demo","clientCode":"web","titleKey":"插件联调","sortOrder":50,
                       "page":{"kind":"react-esm.v1","module":"ui/echo.mjs","style":"ui/echo.css","endpoints":["echo"]}}]}}
                    """.getBytes(StandardCharsets.UTF_8), List.of(DemoController.class)));
            add(jar, "ui/echo.css", """
                    [data-plugin="echo-demo"] .echo-result { margin-top:20px; border-left:3px solid #165dff;
                      padding:12px 16px; background:var(--color-fill-1); overflow-wrap:anywhere }
                    """.getBytes(StandardCharsets.UTF_8));
            add(jar, "ui/echo.mjs", """
                    export function createPage({React, ui}) {
                      const h = React.createElement;
                      return function Echo({api}) {
                        const [message, show] = React.useState("点击按钮，验证当前租户的插件接口权限。");
                        const [busy, loading] = React.useState(false);
                        async function check(){
                          loading(true);
                          try { const value = await api.call("echo"); show("调用成功 · 请求编号 " + value.request); }
                          catch (e) { show(e.status === 403 ? "当前账号没有接口权限" : "调用失败，请重新进入页面"); }
                          finally { loading(false); }
                        }
                        return h(ui.Card,{title:"插件联调"},
                          h(ui.Button,{type:"primary",onClick:check,loading:busy},"调用插件接口"),
                          h("div",{className:"echo-result",role:"status"},message));
                      }
                    }
                    """.getBytes(StandardCharsets.UTF_8));
        }
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()));
        Files.write(store.resolve(hash + ".jar"), bytes.toByteArray());
        return new PluginRelease("test", "echo-demo", version,
                new PluginRelease.Artifact("example.echo", version, hash), List.of(), Map.of());
    }

    private static void add(JarOutputStream jar, String path, byte[] content) throws Exception {
        var entry = new JarEntry(path);
        entry.setTime(0);
        jar.putNextEntry(entry);
        jar.write(content);
        jar.closeEntry();
    }
}
