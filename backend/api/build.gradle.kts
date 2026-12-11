plugins {
    `java-library`
    id("org.springframework.boot")
}

springBoot {
    mainClass.set("ru.hgd.sdlc.bootstrap.ApiApplication")
}

dependencies {
    implementation(project(":core"))
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-aop")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.security:spring-security-core")
    implementation("org.springframework:spring-tx")

    runtimeOnly("org.postgresql:postgresql")
    runtimeOnly("com.h2database:h2")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    testImplementation("org.mockito:mockito-core")
    testImplementation("org.springframework.security:spring-security-web")
}


tasks.named<ProcessResources>("processTestResources") {
    from(rootProject.layout.projectDirectory.dir("src/main/resources")) {
        include("release-notes/app-release-notes.md")
    }
}
