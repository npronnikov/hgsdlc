plugins {
    `java-library`
    id("org.springframework.boot")
}

springBoot {
    mainClass.set("ru.hgd.sdlc.bootstrap.ApiApplication")
}

dependencies {
    implementation(project(":modules:scheduling"))
    implementation(project(":modules:notifications"))
    implementation(project(":modules:analytics"))
    implementation(project(":modules:analytics-metrics"))
    implementation(project(":runtime-composition"))
    implementation(project(":event-stream"))
    implementation(project(":modules:catalog:authoring"))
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
}
