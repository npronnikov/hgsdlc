plugins {
    `java-library`
    id("org.springframework.boot")
}

springBoot {
    mainClass.set("ru.hgd.sdlc.bootstrap.ApiApplication")
}

dependencies {
    implementation(project(":modules:user-activity-api"))
    implementation(project(":modules:user-activity"))
    implementation(project(":modules:scheduling"))
    implementation(project(":modules:notifications"))
    implementation(project(":modules:analytics"))
    implementation(project(":modules:analytics-metrics"))
    implementation(project(":runtime-composition"))
    implementation(project(":event-stream"))
    implementation(project(":modules:catalog:authoring"))
    implementation(project(":shared-kernel"))
    implementation(project(":modules:orchestration"))
    implementation(project(":modules:orchestration-api"))
    implementation(project(":modules:identity"))
    implementation(project(":modules:projects"))
    implementation(project(":modules:integrations"))
    implementation(project(":modules:catalog"))
    implementation(project(":modules:configuration"))
    implementation(project(":modules:assistant"))
    implementation(project(":modules:evaluation"))
    implementation(project(":modules:evaluation:workflow"))
    implementation(project(":modules:runtime-settings"))
    implementation(project(":modules:analytics-api"))
    implementation(project(":modules:analytics:observability"))
    implementation(project(":modules:notifications-api"))
    implementation(project(":modules:scheduling:receiver"))
    implementation(project(":modules:http-streaming"))
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml")
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-aop")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.security:spring-security-core")
    implementation("org.springframework.security:spring-security-oauth2-jose")
    implementation("org.springframework:spring-tx")
    implementation("org.springframework:spring-jdbc")

    runtimeOnly("org.postgresql:postgresql")
    runtimeOnly("com.h2database:h2")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    testImplementation("org.mockito:mockito-core")
    testImplementation("org.springframework.security:spring-security-web")
    testImplementation("jakarta.persistence:jakarta.persistence-api")
    testImplementation("org.springframework.data:spring-data-commons")
}
