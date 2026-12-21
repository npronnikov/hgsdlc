plugins {
    `java-library`
}

dependencies {
    api(project(":modules:user-activity-api"))
    implementation(project(":shared-kernel"))
    implementation(project(":modules:identity"))
    implementation(project(":modules:orchestration"))
    implementation(project(":modules:runtime-settings"))
    implementation(project(":modules:configuration"))
    implementation(project(":modules:assistant"))
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.kafka:spring-kafka")
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    implementation("org.slf4j:slf4j-api")
    testImplementation(project(":database-schema"))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("com.h2database:h2")
    testRuntimeOnly("org.postgresql:postgresql")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
}
