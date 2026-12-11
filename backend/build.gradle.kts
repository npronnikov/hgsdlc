import org.springframework.boot.gradle.tasks.run.BootRun
import java.io.ByteArrayOutputStream
import java.io.File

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
    implementation("net.java.dev.jna:jna:5.13.0")

    // Database
    runtimeOnly("org.postgresql:postgresql")
    runtimeOnly("com.h2database:h2")
    implementation("org.liquibase:liquibase-core")

    // Jackson
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.17.1")
    implementation("com.networknt:json-schema-validator:1.0.87")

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

    // Legacy OLE2 office extraction (.doc/.xls user attachments); docx/xlsx stay on the JDK extractor
    implementation("org.apache.poi:poi:5.5.1")
    implementation("org.apache.poi:poi-scratchpad:5.5.1")

    // OIDC resource server: JWT-валидация внешнего IdP (nimbus-jose-jwt, spring-security-oauth2-jose)
    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")

    // Журнал действий: адаптеры записи и чтения событий в Kafka. Включаются настройками
    // audit.user-activity.sink и audit.user-activity.kafka.consumer.enabled; без них не активны.
    implementation("org.springframework.kafka:spring-kafka")

    // Testing
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("com.tngtech.archunit:archunit-junit5:1.3.0")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    testImplementation("org.testcontainers:kafka")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

dependencyManagement {
    imports {
        mavenBom("org.testcontainers:testcontainers-bom:1.21.4")
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
    // Сьют плоский (2747 тестов, топ-12 занимают 11% времени), поэтому форки дают
    // честное ~N× ускорение. 2 форка × 2g heap + Gradle-оверхед ≈ 5G — под лимит java-раннера.
    maxParallelForks = 2
    maxHeapSize = "2g"
    // The full suite creates many distinct Spring contexts. The cache must hold
    // them all: with maxSize=8 LRU evicts live contexts and sibling suites reboot
    // Spring from scratch (Liquibase+H2 is ~5-7s per boot); 32 keeps every
    // distinct context alive until the run ends.
    systemProperty("spring.test.context.cache.maxSize", "32")
    System.getProperty("runtime.snapshot.update")?.let { systemProperty("runtime.snapshot.update", it) }
}

tasks.named<Test>("test") {
    exclude("**/ExternalAdapterProjectMigrationPostgresTest.class")
    // Поднимает Kafka в контейнере: отдельно от основного прогона, как миграции на Postgres
    exclude("**/UserActivityKafkaRoundTripTest.class")
}

// Адаптеры журнала действий в Kafka на настоящем брокере: площадка пишет в топик,
// читатель кладёт прочитанное в базу.
tasks.register<Test>("auditKafkaTest") {
    description = "Runs the user activity journal Kafka adapters against a real broker"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    filter {
        includeTestsMatching("*.UserActivityKafkaRoundTripTest")
    }
    maxParallelForks = 1
}

tasks.register<Test>("postgresMigrationTest") {
    description = "Runs PostgreSQL migration tests"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    filter {
        includeTestsMatching("*.ExternalAdapterProjectMigrationPostgresTest")
        includeTestsMatching("*.AiClarificationMigrationPostgresTest")
        includeTestsMatching("*.UserActivityMigrationPostgresTest")
    }
    maxParallelForks = 1
}

val generatedBuildInfoDir = layout.buildDirectory.dir("generated/resources")
val skipFrontend = providers.gradleProperty("skipFrontend").map(String::toBoolean).getOrElse(false)
val frontendDir = layout.projectDirectory.dir("../frontend")
val frontendDistDir = frontendDir.dir("dist")
val generatedFrontendResourcesDir = layout.buildDirectory.dir("generated/frontend-resources")
val generatedFrontendStaticDir = generatedFrontendResourcesDir.map { it.dir("static") }
val localNodeBinDir = run {
    val nvmBin = System.getenv("NVM_BIN")?.let(::File)
    if (nvmBin != null && nvmBin.resolve("node").isFile && nvmBin.resolve("npm").isFile) {
        nvmBin
    } else {
        File(System.getProperty("user.home"), ".nvm/versions/node")
            .listFiles()
            ?.filter { it.resolve("bin/node").isFile && it.resolve("bin/npm").isFile }
            ?.maxByOrNull { it.name }
            ?.resolve("bin")
    }
}
val npmCommand = if (System.getProperty("os.name").lowercase().contains("windows")) {
    "npm.cmd"
} else {
    localNodeBinDir?.resolve("npm")?.absolutePath ?: "npm"
}
val npmPath = localNodeBinDir
    ?.let { "${it.absolutePath}${File.pathSeparator}${System.getenv("PATH").orEmpty()}" }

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

val npmInstall by tasks.registering(Exec::class) {
    workingDir = frontendDir.asFile
    inputs.file(frontendDir.file("package.json"))
    inputs.file(frontendDir.file("package-lock.json"))
    outputs.dir(frontendDir.dir("node_modules"))
    npmPath?.let { environment("PATH", it) }
    commandLine(npmCommand, "install")
}

val buildFrontend by tasks.registering(Exec::class) {
    dependsOn(npmInstall)
    workingDir = frontendDir.asFile
    inputs.dir(frontendDir.dir("src"))
    inputs.file(frontendDir.file("index.html"))
    inputs.file(frontendDir.file("package.json"))
    inputs.file(frontendDir.file("package-lock.json"))
    inputs.file(frontendDir.file("tsconfig.json"))
    inputs.file(frontendDir.file("vite.config.ts"))
    outputs.dir(frontendDistDir)
    npmPath?.let { environment("PATH", it) }
    commandLine(npmCommand, "run", "build")
}

val copyFrontendDist by tasks.registering(Copy::class) {
    dependsOn(buildFrontend)
    from(frontendDistDir)
    into(generatedFrontendStaticDir)
}

sourceSets {
    named("main") {
        resources.srcDir(generatedBuildInfoDir)
    }
}

tasks.named("processResources") {
    dependsOn(generateBuildInfo)
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    if (!skipFrontend) {
        dependsOn(copyFrontendDist)
        from(generatedFrontendStaticDir) {
            into("BOOT-INF/classes/static")
        }
    }
}

tasks.withType<BootRun> {
    val activeProfile = System.getProperty("spring.profiles.active")
        ?: System.getenv("SPRING_PROFILES_ACTIVE")
    if (activeProfile.isNullOrBlank()) {
        systemProperty("spring.profiles.active", "local")
    }
}
