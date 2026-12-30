pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
    }
}

rootProject.name = "summer"

include(
    "summer-dependencies",
    "summer-common",
    "summer-mvc",
    "summer-data-jpa",
    "summer-security",
    "summer-cache",
    "summer-plugin",
    "summer-plugin-spring",
    "summer-common-autoconfigure",
    "summer-mvc-autoconfigure",
    "summer-data-jpa-autoconfigure",
    "summer-security-autoconfigure",
    "summer-cache-autoconfigure",
    "summer-plugin-autoconfigure",
    "summer-common-starter",
    "summer-mvc-starter",
    "summer-data-jpa-starter",
    "summer-security-starter",
    "summer-cache-starter",
    "summer-plugin-starter",
    "summer-boot-starter",
    "summer-manage-server",
)
