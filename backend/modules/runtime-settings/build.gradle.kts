plugins {
    `java-library`
}

dependencies {
    api(project(":modules:orchestration"))
    api(project(":modules:assistant"))
    implementation("org.springframework:spring-context")
    implementation("org.springframework:spring-tx")
    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}
