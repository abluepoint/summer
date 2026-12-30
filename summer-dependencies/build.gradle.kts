plugins {
    `java-platform`
}

javaPlatform {
    allowDependencies()
}

dependencies {
    api(platform(libs.spring.boot.bom))
    api(platform(libs.spring.cloud.bom))
    api(platform(libs.spring.modulith.bom))

    constraints {
        api(libs.felix.framework)
        api(libs.felix.cm.json)
        api(libs.felix.configadmin)
        api(libs.karaf.features)
        api(libs.parsson)
        api(project(":summer-common"))
        api(project(":summer-mvc"))
        api(project(":summer-data-jpa"))
        api(project(":summer-security"))
        api(project(":summer-cache"))
        api(project(":summer-plugin"))
        api(project(":summer-plugin-spring"))
        api(project(":summer-common-autoconfigure"))
        api(project(":summer-mvc-autoconfigure"))
        api(project(":summer-data-jpa-autoconfigure"))
        api(project(":summer-security-autoconfigure"))
        api(project(":summer-cache-autoconfigure"))
        api(project(":summer-plugin-autoconfigure"))
        api(project(":summer-common-starter"))
        api(project(":summer-mvc-starter"))
        api(project(":summer-data-jpa-starter"))
        api(project(":summer-security-starter"))
        api(project(":summer-cache-starter"))
        api(project(":summer-plugin-starter"))
        api(project(":summer-boot-starter"))
    }
}
