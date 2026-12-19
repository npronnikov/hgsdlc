plugins {
    `java-library`
    id("org.springframework.boot")
}

springBoot {
    mainClass.set("ru.hgd.sdlc.bootstrap.WorkerApplication")
}

dependencies {
    implementation(project(":modules:evaluation:execution"))
    implementation(project(":modules:orchestration:execution"))
    implementation(project(":modules:notifications"))
    implementation(project(":modules:analytics-metrics"))
    implementation(project(":runtime-composition"))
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
    implementation(project(":modules:scheduling:receiver"))
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml")
    implementation("net.java.dev.jna:jna:5.13.0")
    implementation("org.slf4j:slf4j-api")
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework:spring-jdbc")
    implementation("org.springframework:spring-tx")

    runtimeOnly("org.postgresql:postgresql")
    runtimeOnly("com.h2database:h2")

    testImplementation(project(":modules:notifications-api"))
    testImplementation("org.assertj:assertj-core")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    testImplementation("org.mockito:mockito-core")
    testImplementation("org.springframework:spring-test")
    testImplementation("org.liquibase:liquibase-core")
    testImplementation("jakarta.persistence:jakarta.persistence-api")
    testImplementation("org.springframework.data:spring-data-commons")
    testRuntimeOnly(project(":database-schema"))

    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
}
