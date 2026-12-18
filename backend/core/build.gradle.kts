plugins {
    `java-library`
}

dependencies {
    api(project(":modules:analytics:observability"))
    api(project(":modules:evaluation:workflow"))
    api(project(":modules:runtime-settings"))
    api(project(":modules:http-streaming"))
    api(project(":database-schema"))
    api(project(":modules:configuration"))
    api(project(":modules:orchestration"))
    api(project(":shared-kernel"))
    api(project(":modules:scheduling:receiver"))
    api(project(":modules:identity"))
    api(project(":modules:projects"))
    api(project(":modules:integrations"))
    api(project(":modules:catalog"))
    api(project(":modules:notifications-api"))
    api(project(":modules:analytics-api"))
    api(project(":modules:evaluation"))
    api(project(":modules:assistant"))
    // Legacy OLE2 attachment extraction (.doc/.xls); .docx/.xlsx use the JDK extractor.
    implementation("org.apache.poi:poi:5.5.1")
    implementation("org.apache.poi:poi-scratchpad:5.5.1")

    implementation("com.fasterxml.jackson.core:jackson-annotations")
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.17.1")
    implementation("com.networknt:json-schema-validator:1.0.87")
    implementation("org.freemarker:freemarker:2.3.34")
    implementation("org.yaml:snakeyaml")

    api("jakarta.persistence:jakarta.persistence-api")
    api("org.springframework:spring-context")
    api("org.springframework.data:spring-data-commons")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.liquibase:liquibase-core")
    implementation("org.springframework.boot:spring-boot-actuator")

    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework:spring-tx")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    testRuntimeOnly("com.h2database:h2")
    testRuntimeOnly("org.postgresql:postgresql")

    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
}
