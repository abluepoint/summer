plugins { `java-library` }

dependencies {
    api(platform(project(":summer-dependencies")))
    api(project(":summer-common"))
    api("org.springframework.data:spring-data-redis")
    api("org.springframework:spring-jdbc")
    api("tools.jackson.core:jackson-databind")
    api("io.micrometer:micrometer-core")
    implementation("com.github.ben-manes.caffeine:caffeine")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("com.h2database:h2")
    testRuntimeOnly("io.lettuce:lettuce-core")
    testRuntimeOnly("com.mysql:mysql-connector-j")
}
