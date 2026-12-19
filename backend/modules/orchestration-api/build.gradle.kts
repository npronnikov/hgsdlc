plugins {
    `java-library`
}

dependencies {
    implementation(project(":shared-kernel"))
    api("com.fasterxml.jackson.core:jackson-annotations")
}
