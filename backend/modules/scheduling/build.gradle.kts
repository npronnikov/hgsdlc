plugins {
    `java-library`
}

dependencies {
    implementation(project(":modules:analytics-api"))
    implementation(project(":modules:scheduling:receiver"))
    implementation("com.github.kagkarlsson:db-scheduler:17.0.0")
    implementation("org.springframework:spring-context")
    implementation("org.springframework:spring-jdbc")
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation("org.springframework.boot:spring-boot-actuator")
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    testImplementation(project(":database-schema"))
    // Общая PostgreSQL для Docker-тестов (TestPostgres): один контейнер на JVM, база класса — из шаблона
    testImplementation(testFixtures(project(":database-schema")))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-jdbc")
    testImplementation("org.liquibase:liquibase-core")
    testImplementation("org.awaitility:awaitility")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    testRuntimeOnly("org.postgresql:postgresql")
    testRuntimeOnly("com.h2database:h2")
}
