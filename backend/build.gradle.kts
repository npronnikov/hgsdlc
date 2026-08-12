import org.springframework.boot.gradle.tasks.run.BootRun
import java.io.ByteArrayOutputStream

plugins {
    java
    id("org.springframework.boot") version "3.3.0"
    id("io.spring.dependency-management") version "1.1.5"
}

group = "ru.hgd"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

configurations {
    compileOnly {
        extendsFrom(configurations.annotationProcessor.get())
    }
}

repositories {
    mavenCentral()
}

dependencies {
    // Spring Boot
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-aop")
    implementation("org.apache.httpcomponents.core5:httpcore5")

    // Database
    runtimeOnly("org.postgresql:postgresql")
    runtimeOnly("com.h2database:h2")
    implementation("org.liquibase:liquibase-core")

    // Jackson
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.17.1")
    implementation("com.networknt:json-schema-validator:1.0.87")

    implementation("com.github.ben-manes.caffeine:caffeine")

    // Spring Shell for CLI
    implementation("org.springframework.shell:spring-shell-starter:3.2.0")

    // Lombok
    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
    testCompileOnly("org.projectlombok:lombok:1.18.42")
    testAnnotationProcessor("org.projectlombok:lombok:1.18.42")

    // Cryptography (optional, for enhanced Ed25519 support)
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("org.freemarker:freemarker:2.3.34")

    // Testing
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("com.tngtech.archunit:archunit-junit5:1.3.0")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

dependencyManagement {
    imports {
        mavenBom("org.testcontainers:testcontainers-bom:1.19.8")
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
    System.getProperty("runtime.snapshot.update")?.let { systemProperty("runtime.snapshot.update", it) }
}

val generatedBuildInfoDir = layout.buildDirectory.dir("generated/resources")

val generateBuildInfo by tasks.registering {
    outputs.dir(generatedBuildInfoDir)
    doLast {
        val stdout = ByteArrayOutputStream()
        val stderr = ByteArrayOutputStream()
        val result = exec {
            commandLine("git", "rev-parse", "HEAD")
            standardOutput = stdout
            errorOutput = stderr
            isIgnoreExitValue = true
        }
        val commitSha = if (result.exitValue == 0) stdout.toString().trim() else "unknown"
        val normalizedCommitSha = commitSha.ifBlank { "unknown" }
        val buildInfoFile = generatedBuildInfoDir.get().file("build-info/application-build.properties").asFile
        buildInfoFile.parentFile.mkdirs()
        buildInfoFile.writeText(
            """
            build.commit=$normalizedCommitSha
            build.commit.short=${normalizedCommitSha.take(7)}
            """.trimIndent() + "\n"
        )
    }
}

sourceSets {
    named("main") {
        resources.srcDir(generatedBuildInfoDir)
    }
}

tasks.named("processResources") {
    dependsOn(generateBuildInfo)
}

tasks.withType<BootRun> {
    val activeProfile = System.getProperty("spring.profiles.active")
        ?: System.getenv("SPRING_PROFILES_ACTIVE")
    if (activeProfile.isNullOrBlank()) {
        systemProperty("spring.profiles.active", "local")
    }
}
