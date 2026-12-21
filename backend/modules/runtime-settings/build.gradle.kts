plugins {
    `java-library`
}

dependencies {
    api(project(":modules:analytics-api"))
    api(project(":modules:assistant"))
    api(project(":modules:configuration"))
    api(project(":modules:orchestration"))
    implementation(project(":modules:catalog"))
    implementation(project(":modules:integrations"))
    implementation(project(":modules:orchestration-api"))
    implementation(project(":modules:projects"))
    implementation(project(":shared-kernel"))
    implementation("org.springframework.boot:spring-boot")
    implementation("org.springframework:spring-context")
    implementation("org.springframework:spring-tx")
    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}
