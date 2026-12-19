plugins {
    `java-library`
}

base {
    archivesName.set("catalog-authoring")
}

dependencies {
    implementation(project(":modules:catalog"))
    implementation(project(":modules:integrations"))
    implementation(project(":shared-kernel"))
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml")
    implementation("org.springframework:spring-jdbc")
    implementation("org.springframework:spring-tx")
    implementation("org.springframework:spring-context")
    implementation("org.springframework.boot:spring-boot-starter-logging")
    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}
