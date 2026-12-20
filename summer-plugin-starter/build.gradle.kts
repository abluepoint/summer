plugins { `java-library` }

dependencies {
    api(platform(project(":summer-dependencies")))
    api(project(":summer-common-starter"))
    api(project(":summer-plugin-autoconfigure"))
}
