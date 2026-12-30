plugins { java }

java.toolchain.languageVersion.set(JavaLanguageVersion.of(21))
version = providers.gradleProperty("pluginVersion").getOrElse("1.0.0")
val publisher = "example"
val symbolicName = "example.hello.summer"
val approvalIndex = providers.gradleProperty("catalogIndex").getOrElse("0")
require(approvalIndex.matches(Regex("0|[1-9][0-9]*"))) { "catalogIndex must be a nonnegative integer" }
require(version.toString().matches(Regex("""[0-9]+(\.[0-9]+){2}(\.[A-Za-z0-9_-]+)?"""))) {
    "Use a Bundle version such as 1.0.0"
}

// Compile against the exact host distribution. None of these JARs belongs in the plugin.
val host = file(providers.gradleProperty("hostJar").getOrElse(
    "../../../../summer-manage-server/build/libs/summer-manage-server.jar"))
val apiDir = layout.buildDirectory.dir("host-api")
val extractApi by tasks.registering(Sync::class) {
    from(zipTree(host)) {
        include("BOOT-INF/lib/summer-plugin-*.jar",
                "BOOT-INF/lib/org.apache.felix.framework-*.jar",
                "BOOT-INF/lib/tomcat-embed-core-*.jar")
        exclude("**/summer-plugin-autoconfigure-*.jar", "**/summer-plugin-starter-*.jar")
        includeEmptyDirs = false
    }
    into(apiDir)
}

val probe = sourceSets.create("probe")
val apiJars = fileTree(apiDir) { include("**/*.jar") }.builtBy(extractApi)
dependencies {
    compileOnly(apiJars.matching { exclude("**/tomcat-*.jar") })
    add(probe.compileOnlyConfigurationName, apiJars)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
}

tasks.jar {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    manifest.attributes(
        "Bundle-ManifestVersion" to "2",
        "Bundle-SymbolicName" to symbolicName,
        "Bundle-Version" to project.version,
        "Bundle-Name" to "Summer Greeting",
        "Bundle-Vendor" to publisher,
        "Bundle-Description" to "A tenant greeting page and a read-only HTTP endpoint",
        "Bundle-Activator" to "example.greeting.GreetingEndpoint",
        "Import-Package" to "org.osgi.framework,com.abluepoint.summer.plugin.spi;version=\"[1,2)\""
    )
}

// Run the host's packaged Felix and Karaf in a short-lived process, with no HTTP server or database.
tasks.register<JavaExec>("verifyPlugin") {
    group = "verification"
    description = "Verify the greeting bundle and prepare files for review."
    dependsOn(tasks.jar, probe.classesTaskName)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = files(host)
    mainClass.set("org.springframework.boot.loader.launch.PropertiesLauncher")
    systemProperty("loader.main", "example.check.VerifyPlugin")
    systemProperty("loader.path", probe.output.classesDirs.asPath)
    args(tasks.jar.get().archiveFile.get().asFile.absolutePath, layout.buildDirectory.get().asFile.absolutePath,
         publisher, project.name, project.version.toString(), symbolicName, approvalIndex)
}
