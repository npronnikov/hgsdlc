plugins {
    `java-library`
}

dependencies {
    implementation(project(":modules:user-activity-api"))
    implementation(project(":modules:catalog"))
    implementation(project(":modules:configuration"))
    implementation(project(":modules:evaluation"))
    implementation(project(":modules:identity"))
    implementation(project(":modules:integrations"))
    implementation(project(":modules:notifications-api"))
    implementation(project(":modules:orchestration"))
    implementation(project(":modules:orchestration-api"))
    implementation(project(":modules:projects"))
    implementation(project(":modules:scheduling:receiver"))
    implementation(project(":shared-kernel"))
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml")
    implementation("org.slf4j:slf4j-api")
    implementation("org.springframework.boot:spring-boot")
    implementation("org.springframework:spring-tx")
    implementation("jakarta.annotation:jakarta.annotation-api")

    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")

    testImplementation("org.assertj:assertj-core")
    testImplementation("org.mockito:mockito-core")
    testImplementation("org.springframework:spring-test")
}
