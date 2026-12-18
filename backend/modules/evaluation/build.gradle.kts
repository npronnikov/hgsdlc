plugins {
    `java-library`
}

dependencies {
    implementation(project(":shared-kernel"))
    implementation(project(":modules:identity"))
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("org.slf4j:slf4j-api")
    implementation("org.springframework:spring-context")
    implementation("org.springframework:spring-jdbc")
    implementation("org.springframework:spring-tx")
    implementation("com.networknt:json-schema-validator:1.0.87")
    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
    testRuntimeOnly("com.h2database:h2")
}
