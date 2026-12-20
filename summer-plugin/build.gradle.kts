plugins { `java-library` }

// These are installed into Felix, never loaded a second time by Spring Boot.
val bootstrapBundles by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    api(platform(project(":summer-dependencies")))
    implementation(project(":summer-common"))
    implementation(libs.felix.framework)
    implementation("tools.jackson.core:jackson-databind")
    implementation("org.slf4j:slf4j-api")
    runtimeOnly(libs.felix.cm.json) { isTransitive = false }
    runtimeOnly("org.glassfish.jaxb:jaxb-runtime")
    runtimeOnly(libs.parsson)
    bootstrapBundles(libs.felix.configadmin)
    bootstrapBundles(libs.karaf.features)
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation(libs.bndlib)
}

tasks.processResources {
    from(bootstrapBundles) {
        into("META-INF/summer/osgi")
        rename("(.+)-[0-9]+[.][0-9]+[.][0-9]+[.]jar", "$1.jar")
    }
}
