plugins {
    `java-library`
}

dependencies {
    api(platform(project(":summer-dependencies")))
    api("org.springframework:spring-context")
    api("org.slf4j:slf4j-api")
    implementation("com.fasterxml.jackson.core:jackson-annotations")
    // Only needed by Jackson clients reading a typed ApiResponse<T>.
    compileOnly("tools.jackson.core:jackson-databind")

    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.assertj:assertj-core")
}
