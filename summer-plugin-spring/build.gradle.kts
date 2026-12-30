plugins { `java-library` }

dependencies {
    api(platform(project(":summer-dependencies")))
    api(project(":summer-plugin"))
    api("org.springframework:spring-tx")
    api("org.springframework:spring-jdbc")
    implementation(project(":summer-mvc"))
    implementation("jakarta.annotation:jakarta.annotation-api")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("com.h2database:h2")
}
