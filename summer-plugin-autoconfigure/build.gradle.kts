plugins { `java-library` }

dependencies {
    api(platform(project(":summer-dependencies")))
    api(project(":summer-plugin"))
    api(project(":summer-plugin-spring"))
    api("org.springframework.boot:spring-boot-autoconfigure")
    annotationProcessor(platform(project(":summer-dependencies")))
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}
