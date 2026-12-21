plugins {
    `java-library`
}

dependencies {
    implementation(project(":modules:user-activity-api"))
    implementation(project(":modules:user-activity"))
    implementation(project(":modules:analytics:observability"))
    implementation(project(":modules:evaluation:workflow"))
    implementation(project(":modules:runtime-settings"))
    runtimeOnly(project(":database-schema"))
    implementation(project(":modules:configuration"))
    implementation(project(":modules:orchestration"))
    implementation(project(":shared-kernel"))
    implementation(project(":modules:scheduling:receiver"))
    implementation(project(":modules:identity"))
    implementation(project(":modules:projects"))
    implementation(project(":modules:integrations"))
    implementation(project(":modules:catalog"))
    // Public JobRegistry schedules and WorkerObservabilityHttpClient results use analytics contracts.
    api(project(":modules:analytics-api"))
    implementation(project(":modules:evaluation"))
    implementation(project(":modules:assistant"))
    implementation(project(":modules:orchestration-api"))
    implementation(project(":modules:notifications-api"))
    implementation("com.fasterxml.jackson.core:jackson-annotations")
    implementation("com.fasterxml.jackson.core:jackson-databind")

    implementation("jakarta.persistence:jakarta.persistence-api")
    implementation("org.springframework:spring-context")
    implementation("org.springframework.data:spring-data-commons")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    runtimeOnly("org.liquibase:liquibase-core")
    implementation("org.springframework.boot:spring-boot-actuator")

    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework:spring-tx")
    // Журнал действий: адаптеры записи в топик и чтения из него (UserActivityStoreConfig)
    implementation("org.springframework.kafka:spring-kafka")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    testRuntimeOnly("com.h2database:h2")
    testRuntimeOnly("org.postgresql:postgresql")

    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
}
