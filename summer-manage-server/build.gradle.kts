import java.io.File
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.testing.Test
import org.gradle.process.CommandLineArgumentProvider

plugins {
    alias(libs.plugins.jib)
    alias(libs.plugins.spring.boot)
    java
}

// Historical upgrade tests and H2 fixtures exercise individual pieces of the initialization SQL.
abstract class PrepareLegacyMigrationFixtures : DefaultTask() {
    @get:InputFile
    abstract val initializationSql: RegularFileProperty

    @get:OutputDirectory
    abstract val resources: DirectoryProperty

    @TaskAction
    fun prepare() {
        val sql = initializationSql.get().asFile.readText()
        val sections = Regex("^-- BEGIN (V[0-9_]+__[a-zA-Z0-9_]+\\.sql)\n", RegexOption.MULTILINE)
            .findAll(sql).toList()
        check(sections.isNotEmpty()) { "No historical SQL sections found in the initialization script" }
        val fixtures = resources.get().dir("db/fixtures/mysql").asFile
        fixtures.deleteRecursively()
        fixtures.mkdirs()
        val fixtureEnd = sql.indexOf("-- END LEGACY MIGRATION FIXTURES")
        check(fixtureEnd > sections.last().range.last) { "No end marker for historical SQL fixtures" }
        sections.forEachIndexed { index, section ->
            val end = sections.getOrNull(index + 1)?.range?.first ?: fixtureEnd
            fixtures.resolve(section.groupValues[1]).writeText(sql.substring(section.range.last + 1, end))
        }
    }
}

val prepareLegacyMigrationFixtures by tasks.registering(PrepareLegacyMigrationFixtures::class) {
    initializationSql.set(layout.projectDirectory.file("src/main/resources/db/migration/mysql/V1_0_1__initialize_summer.sql"))
    resources.set(layout.buildDirectory.dir("generated/legacy-migration-fixtures"))
}

// Compile each example independently. No plugin class belongs on the host test classpath.
fun pluginFixture(id: String, symbolicName: String, label: String, description: String,
                  variant: String = "main", version: String = "1.0.0") {
    val example = id.removeSuffix("-$variant")
    val sources = rootProject.layout.projectDirectory.dir("docs/guides/examples/$example/src")
    val src = sources.dir(variant)
    val target = layout.buildDirectory.dir("spring-example/$id")
    val taskName = id.split('-').joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }
    val compile = tasks.register<JavaCompile>("compile${taskName}Example") {
        source(src.dir("java"))
        if (variant == "extended") source(sources.dir("scoped/java"))
        if (variant == "configured") source(sources.file("main/java/example/inventory/AssetRepository.java"))
        classpath = sourceSets.main.get().compileClasspath
        destinationDirectory.set(target.map { it.dir("classes") })
    }
    val descriptor = target.map { it.file("summer-plugin.json") }
    val imports = target.map { it.file("imports.mf") }
    val generate = tasks.register<JavaExec>("describe${taskName}Example") {
        val classes = compile.flatMap { it.destinationDirectory }
        val source = src.file("summer-plugin.json")
        inputs.dir(classes)
        inputs.file(source)
        outputs.files(descriptor, imports)
        classpath = sourceSets.main.get().runtimeClasspath
        javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
        mainClass.set("com.abluepoint.summer.plugin.spring.api.SpringPluginPackager")
        args(classes.get().asFile, source.asFile, descriptor.get().asFile, imports.get().asFile)
    }
    val jar = tasks.register<Jar>("${id}ExampleJar") {
        dependsOn(generate)
        from(compile.flatMap { it.destinationDirectory })
        from(src.dir("resources"))
        if (variant != "main") from(sources.dir("main/resources")) { include("ui/inventory.css") }
        from(descriptor) { into("META-INF") }
        manifest.from(imports)
        manifest.attributes("Bundle-ManifestVersion" to "2", "Bundle-SymbolicName" to symbolicName,
            "Bundle-Version" to version, "Bundle-Name" to label, "Bundle-Vendor" to "example",
            "Bundle-Description" to description)
        archiveFileName.set("$id.jar")
        destinationDirectory.set(target.map { it.dir("bundle") })
    }
    tasks.processTestResources { from(jar) { into("fixtures") } }
}
pluginFixture("task-example", "example.task.example", "Scheduled checks", "Platform checks with typed parameters", version = "1.0.2")
pluginFixture("hello-spring", "example.hello.spring", "Spring Greeting",
    "Spring MVC, dependency injection and read-only transactions")
pluginFixture("plugin-data", "example.inventory", "Asset Ledger", "Scoped plugin DataSource and JDBC transactions")
pluginFixture("plugin-data-configured", "example.inventory", "Asset Ledger", "Read authorized published configuration",
    "configured", "1.1.0")
pluginFixture("plugin-data-scoped", "example.inventory", "Asset Ledger", "Managed asset record ranges",
    "scoped", "2.0.0")
pluginFixture("plugin-data-extended", "example.inventory", "Asset Ledger", "Controlled asset detail and attachments",
    "extended", "2.1.0")
tasks.processTestResources { from(prepareLegacyMigrationFixtures) }

// Use the native helper on developer machines. Cross-platform release jobs
// supply linux-amd64/ and linux-arm64/ under -PsummerRuntimeHelpersDir.
val clientSource = rootProject.layout.projectDirectory.dir("summer-client")
val helperDirectory = providers.gradleProperty("summerRuntimeHelpersDir").orNull
val helperPlatform = if (System.getProperty("os.name").startsWith("Mac")) "macos"
    else "linux-" + if (System.getProperty("os.arch") in listOf("aarch64", "arm64")) "arm64" else "amd64"
val buildFileHelper by tasks.registering(Exec::class) {
    workingDir(clientSource)
    inputs.files(clientSource.file("Cargo.toml"), clientSource.file("Cargo.lock"))
    inputs.dir(clientSource.dir("src"))
    outputs.file(clientSource.file("target/release/summer-runtime-helper"))
    commandLine("cargo", "build", "--locked", "--release", "--bin", "summer-runtime-helper", "--target-dir", "target")
}
tasks.processResources {
    if (helperDirectory == null) {
        dependsOn(buildFileHelper)
        from(clientSource.file("target/release/summer-runtime-helper")) { into("development/$helperPlatform") }
    } else {
        from(helperDirectory) {
            include("linux-amd64/summer-runtime-helper", "linux-arm64/summer-runtime-helper", "macos/summer-runtime-helper")
            into("development")
        }
    }
}

dependencies {
    implementation(platform(project(":summer-dependencies")))
    implementation(project(":summer-boot-starter"))
    implementation(project(":summer-plugin-starter"))
    implementation(project(":summer-data-jpa"))
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-micrometer-tracing-opentelemetry")
    implementation("io.micrometer:micrometer-tracing-bridge-otel")
    implementation("io.micrometer:micrometer-registry-prometheus")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("org.springframework.session:spring-session-data-redis")
    implementation("org.springframework.boot:spring-boot-starter-quartz")
    implementation("org.springframework.boot:spring-boot-starter-websocket")
    implementation("io.netty:netty-codec-http")
    implementation("com.github.ben-manes.caffeine:caffeine")
    implementation(libs.resilience4j.circuitbreaker)
    implementation(libs.resilience4j.retry)
    implementation(libs.resilience4j.ratelimiter)
    implementation(libs.resilience4j.bulkhead)
    implementation(libs.resilience4j.timelimiter)
    implementation("org.springframework.modulith:spring-modulith-starter-core")
    implementation("org.flywaydb:flyway-core")
    implementation("org.eclipse.angus:jakarta.mail")
    implementation("org.jsoup:jsoup:1.24.1")
    implementation("commons-codec:commons-codec")
    implementation("com.google.zxing:core:3.5.4")
    implementation("software.amazon.awssdk:s3:2.59.10")
    implementation("software.amazon.awssdk:url-connection-client:2.59.10")
    runtimeOnly("org.xerial:sqlite-jdbc")
    runtimeOnly("com.mysql:mysql-connector-j")
    runtimeOnly("org.flywaydb:flyway-mysql")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation(platform(project(":summer-dependencies")))
    testCompileOnly(libs.felix.framework)
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-oauth2-authorization-server-test")
    testImplementation("org.springframework.security:spring-security-test")
    testImplementation("org.springframework.modulith:spring-modulith-starter-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-mysql")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("com.h2database:h2")
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName.set("summer-manage-server.jar")
}

jib {
    from {
        image = "eclipse-temurin:21-jre-jammy"
        platforms {
            platform {
                os = "linux"
                architecture = "amd64"
            }
            platform {
                os = "linux"
                architecture = "arm64"
            }
        }
    }
    container {
        mainClass = "com.abluepoint.summer.sample.SummerSampleApplication"
        ports = listOf("8080")
        workingDirectory = "/app"
    }
}

tasks.matching { it.name in setOf("jib", "jibDockerBuild", "jibBuildTar") }.configureEach {
    doFirst {
        val helpers = helperDirectory?.let { file(it) }
        check(helpers != null && listOf("amd64", "arm64").all {
            helpers.resolve("linux-$it/summer-runtime-helper").isFile
        }) { "Run summer-client/build-helpers.sh and pass -PsummerRuntimeHelpersDir=<output> for the dual-platform image" }
    }
    notCompatibleWithConfigurationCache("Jib uses the Gradle project during image build")
}

// Keep class directories lazy: candidate validation relocates each project's buildDirectory.
class ProductionClassesArgumentProvider(
    @get:Classpath val outputs: FileCollection
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> {
        // Empty starter SourceSets produce no directory; all main classes tasks still run.
        val directories = outputs.files.filter { it.isDirectory }.map { it.absolutePath }.sorted()
        check(directories.isNotEmpty()) { "No compiled main outputs for the exception architecture guard" }
        return listOf("-Dsummer.architecture.productionClasses=" + directories.joinToString(File.pathSeparator))
    }
}

gradle.projectsEvaluated {
    val mains = rootProject.allprojects.mapNotNull { module ->
        module.extensions.findByType<SourceSetContainer>()?.findByName("main")?.let { module to it }
    }
    val productionClasses = files(mains.map { (_, main) -> main.output.classesDirs })
    val repoRoot = rootProject.projectDir
    val catalogFiles = listOf("docs/guides/return-codes.md", "docs/guides/return-codes.json",
        "summer-ui/src/utils/returnCodes.ts").map { repoRoot.resolve(it) }
    tasks.register<JavaExec>("generateReturnCodes") {
        group = "documentation"
        description = "Regenerate the HTTP return code catalog and TypeScript constants"
        dependsOn(tasks.testClasses, mains.map { (module, main) -> module.tasks.named(main.classesTaskName) })
        classpath = productionClasses + sourceSets.test.get().runtimeClasspath
        jvmArgumentProviders.add(ProductionClassesArgumentProvider(productionClasses))
        mainClass.set("com.abluepoint.summer.sample.architecture.ReturnCodeCatalog")
        args(repoRoot.absolutePath)
    }
    tasks.named<Test>("test") {
        inputs.files(catalogFiles)
        systemProperty("summer.catalog.root", repoRoot.absolutePath)
        // Spring integration contexts and the architecture scan otherwise exhaust one long-lived worker.
        maxHeapSize = "1024m"
        forkEvery = 16
        systemProperty("spring.test.context.cache.maxSize", "4")
        dependsOn(mains.map { (module, main) -> module.tasks.named(main.classesTaskName) })
        // Load owned types from their declared outputs before dependency JAR copies.
        classpath = productionClasses + classpath
        jvmArgumentProviders.add(ProductionClassesArgumentProvider(productionClasses))
    }
}

// Explicit native verification only. Uses two JVMs, a freshly owned MySQL schema and a Redis prefix.
tasks.register<JavaExec>("cacheClusterCheck") {
    group = "verification"
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.abluepoint.summer.verification.CacheClusterCheck")
    maxHeapSize = "768m"
}

// Exercise nested JAR class loading without starting a second management server.
tasks.register<JavaExec>("pluginBootCheck") {
    group = "verification"
    dependsOn(tasks.testClasses, tasks.bootJar)
    classpath = files(tasks.bootJar.flatMap { it.archiveFile })
    mainClass.set("org.springframework.boot.loader.launch.PropertiesLauncher")
    systemProperty("loader.main", "com.abluepoint.summer.verification.PluginBootCheck")
    args(layout.buildDirectory.dir("plugin-example").get().asFile.absolutePath)
    systemProperty("loader.path", sourceSets.test.get().output.classesDirs.asPath)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
}

// Opt-in native probe. Operates only on fresh local namespaces, never on the configured application schema.
tasks.register<JavaExec>("pluginMySqlCheck") {
    group = "verification"
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.abluepoint.summer.verification.PluginMySqlCheck")
    standardInput = System.`in`
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
}
