plugins {
    `java-library`
}

dependencies {
    api(project(":shared-kernel"))
    api("com.fasterxml.jackson.core:jackson-annotations")
}
