plugins { java }
repositories { mavenCentral() }

java.toolchain.languageVersion.set(JavaLanguageVersion.of(21))
val variant = providers.gradleProperty("variant").getOrElse("main")
val variants = mapOf("main" to "1.0.0", "configured" to "1.1.0", "scoped" to "2.0.0")
require(variant in variants)
version = providers.gradleProperty("pluginVersion").getOrElse(variants.getValue(variant))
if (variant != "main") {
    require(version == variants.getValue(variant))
    layout.buildDirectory.set(layout.projectDirectory.dir("build/$variant"))
    sourceSets.main {
        java.setSrcDirs(listOf("src/$variant/java"))
        resources.setSrcDirs(listOf("src/$variant/resources"))
    }
    if (variant == "configured") tasks.compileJava { source("src/main/java/example/inventory/AssetRepository.java") }
    tasks.processResources { from("src/main/resources") { include("ui/inventory.css") } }
}
val publisher = "example"
val symbolicName = "example.inventory"
val approvalIndex = providers.gradleProperty("catalogIndex").getOrElse("0")
require(approvalIndex.matches(Regex("0|[1-9][0-9]*")))
val host = file(providers.gradleProperty("hostJar").getOrElse(
    "../../../../summer-manage-server/build/libs/summer-manage-server.jar"))
val apiDir = layout.buildDirectory.dir("host-api")
val extractApi by tasks.registering(Sync::class) {
    from(zipTree(host)) {
        include("BOOT-INF/lib/summer-plugin-*.jar", "BOOT-INF/lib/summer-mvc-*.jar",
                "BOOT-INF/lib/spring-*.jar", "BOOT-INF/lib/jakarta.annotation-*.jar",
                "BOOT-INF/lib/tomcat-embed-core-*.jar")
        includeEmptyDirs = false
    }
    into(apiDir)
}

val probe = sourceSets.create("probe")
val h2 = configurations.create("probeDatabase")
val apiJars = fileTree(apiDir) { include("**/*.jar") }.builtBy(extractApi)
dependencies {
    compileOnly(apiJars.matching {
        include("**/spring-jdbc-*.jar", "**/summer-plugin-*.jar", "**/summer-mvc-*.jar", "**/spring-web-*.jar", "**/spring-tx-*.jar",
                "**/spring-context-*.jar", "**/spring-beans-*.jar", "**/spring-core-*.jar",
                "**/jakarta.annotation-*.jar")
        exclude("**/*-autoconfigure-*.jar", "**/*-starter-*.jar", "**/summer-plugin-spring-*.jar")
    })
    add(probe.compileOnlyConfigurationName, apiJars)
    add(h2.name,"com.h2database:h2:2.4.240")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
    options.compilerArgs.add("-parameters")
}

val classesDir = tasks.compileJava.flatMap { it.destinationDirectory }
val sourceJson = file("src/$variant/summer-plugin.json")
val descriptor = layout.buildDirectory.file("generated/summer-plugin.json")
val imports = layout.buildDirectory.file("generated/imports.mf")
val generatePlugin by tasks.registering(JavaExec::class) {
    dependsOn(tasks.compileJava)
    inputs.dir(classesDir)
    inputs.file(sourceJson)
    outputs.files(descriptor, imports)
    classpath = files(host)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    mainClass.set("org.springframework.boot.loader.launch.PropertiesLauncher")
    systemProperty("loader.main", "com.abluepoint.summer.plugin.spring.api.SpringPluginPackager")
    args(classesDir.get().asFile, sourceJson, descriptor.get().asFile, imports.get().asFile)
}

tasks.jar {
    dependsOn(generatePlugin)
    from(descriptor) { into("META-INF") }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    manifest.from(imports)
    manifest.attributes(
        "Bundle-ManifestVersion" to "2",
        "Bundle-SymbolicName" to symbolicName,
        "Bundle-Version" to project.version,
        "Bundle-Name" to "Asset Ledger",
        "Bundle-Vendor" to publisher,
        "Bundle-Description" to "Scoped plugin DataSource and JDBC transactions"
    )
}

tasks.register<JavaExec>("verifyPlugin") {
    group = "verification"
    dependsOn(tasks.jar, probe.classesTaskName)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = files(host)
    mainClass.set("org.springframework.boot.loader.launch.PropertiesLauncher")
    systemProperty("loader.main", "example.check.VerifyPlugin")
    systemProperty("loader.path", probe.output.classesDirs.asPath + "," + h2.singleFile.absolutePath)
    args(tasks.jar.get().archiveFile.get().asFile.absolutePath, layout.buildDirectory.get().asFile.absolutePath,
         publisher, project.name, project.version.toString(), symbolicName, approvalIndex)
}
