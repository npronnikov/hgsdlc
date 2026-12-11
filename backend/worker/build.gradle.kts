plugins {
    `java-library`
}

dependencies {
    implementation(project(":core"))
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("net.java.dev.jna:jna:5.13.0")
    implementation("org.slf4j:slf4j-api")
}
