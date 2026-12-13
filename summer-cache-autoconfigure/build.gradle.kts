plugins { `java-library` }

dependencies {
    api(platform(project(":summer-dependencies")))
    api(project(":summer-cache"))
    api("org.springframework.boot:spring-boot-autoconfigure")
    implementation("org.aspectj:aspectjweaver")
    annotationProcessor(platform(project(":summer-dependencies")))
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("com.h2database:h2")
}
