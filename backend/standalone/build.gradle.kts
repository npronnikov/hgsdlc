import org.springframework.boot.gradle.tasks.bundling.BootJar
import org.springframework.boot.gradle.tasks.run.BootRun
import java.io.File

plugins {
    `java-library`
    id("org.springframework.boot")
    id("io.spring.dependency-management")
}

configurations {
    compileOnly {
        extendsFrom(configurations.annotationProcessor.get())
    }
}

dependencies {
    implementation(project(":modules:orchestration:execution"))
    implementation(project(":runtime-composition"))
    implementation(project(":control-plane"))
    implementation(project(":worker"))
    implementation(project(":modules:identity"))
    implementation(project(":modules:orchestration"))
    implementation(project(":modules:orchestration-api"))
    implementation(project(":shared-kernel"))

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

    // Jackson
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.17.1")
    implementation("com.networknt:json-schema-validator:1.0.87")

    // Lombok
    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
    testCompileOnly("org.projectlombok:lombok:1.18.42")
    testAnnotationProcessor("org.projectlombok:lombok:1.18.42")

    // Cryptography (optional, for enhanced Ed25519 support)
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("org.freemarker:freemarker:2.3.34")

    // OIDC resource server: JWT-валидация внешнего IdP (nimbus-jose-jwt, spring-security-oauth2-jose)
    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")

    // Testing
    testImplementation(project(":modules:evaluation:execution"))
    testImplementation(project(":modules:scheduling"))
    testImplementation(project(":modules:notifications"))
    testImplementation(project(":modules:analytics"))
    testImplementation(project(":modules:analytics-metrics"))
    testImplementation(project(":event-stream"))
    testImplementation(project(":modules:catalog:authoring"))
    testImplementation(project(":modules:analytics-api"))
    testImplementation(project(":modules:analytics:observability"))
    testImplementation(project(":modules:assistant"))
    testImplementation(project(":modules:catalog"))
    testImplementation(project(":modules:configuration"))
    testImplementation(project(":modules:evaluation"))
    testImplementation(project(":modules:evaluation:workflow"))
    testImplementation(project(":modules:integrations"))
    testImplementation(project(":modules:notifications-api"))
    testImplementation(project(":modules:projects"))
    testImplementation(project(":modules:runtime-settings"))
    testImplementation(project(":modules:scheduling:receiver"))
    testImplementation(project(":modules:user-audit-api"))
    testImplementation(project(":modules:user-audit"))
    testRuntimeOnly(project(":database-schema"))
    // Общая PostgreSQL для Docker-тестов (TestPostgres): один контейнер на JVM, база класса — из шаблона
    testImplementation(testFixtures(project(":database-schema")))
    testImplementation("org.apache.poi:poi:5.5.1")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("com.tngtech.archunit:archunit-junit5:1.3.0")
    testImplementation("org.liquibase:liquibase-core")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    testImplementation("org.testcontainers:kafka")
    testImplementation("org.postgresql:postgresql")
    // Круговой тест записи журнала действий в Kafka (UserActivityKafkaRoundTripTest) собирает адаптеры модуля user-audit
    testImplementation("org.springframework.kafka:spring-kafka")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

dependencyManagement {
    imports {
        mavenBom("org.testcontainers:testcontainers-bom:1.21.4")
    }
}

tasks.withType<Test>().configureEach {
    workingDir = rootProject.projectDir
}

evaluationDependsOn(":control-plane")
evaluationDependsOn(":worker")

val postgresMigrationTests = listOf(
    "ExternalAdapterProjectMigrationPostgresTest",
    "AiClarificationMigrationPostgresTest",
    "RunExecutionColumnCleanupPostgresTest",
    "ClusterConfigurationMigrationPostgresTest",
    "AuthSessionTokenHashMigrationPostgresTest",
    "UnifiedSecretStoreMigrationPostgresTest",
    "GateVisualReviewMigrationPostgresTest",
)

/** Тестам, поднимающим второй процесс (API и worker) из тестовых классов, нужны класспуты ролей и воркера. */
fun Test.withRoleWorkspaceFixtureClasspaths() {
    mapOf("api" to ":control-plane", "worker" to ":worker").forEach { (role, modulePath) ->
        val roleTestClasspath = project(modulePath).extensions.getByType<SourceSetContainer>()
            .getByName("test").runtimeClasspath
        dependsOn("$modulePath:testClasses")
        inputs.files(roleTestClasspath).withPropertyName("${role}WorkspaceFixtureClasspath")
            .withNormalizer(ClasspathNormalizer::class.java)
        doFirst {
            systemProperty("hgsdlc.test.workspace.$role.classpath", roleTestClasspath.asPath)
        }
    }
    doFirst {
        systemProperty("hgsdlc.test.workspace.launch-worker.classpath", classpath.asPath)
    }
}

tasks.named<Test>("test") {
    // Real Qwen CLI probes are opt-in. The Linux supervisor gate requires every selected test to run.
    if (providers.environmentVariable("QWEN_TEST_CLI").orNull.isNullOrBlank()) {
        useJUnitPlatform { excludeTags("qwen-cli") }
    }
    postgresMigrationTests.forEach { exclude("**/$it.class") }
    // Поднимают Kafka в контейнере: отдельно от основного прогона, как миграции на Postgres
    exclude("**/UserActivityKafkaRoundTripTest*.class")
    exclude("**/UserActivityKafkaJdbcEquivalenceTest.class")
    withRoleWorkspaceFixtureClasspaths()
}

// Docker-классы `test` исключает (список postgresTests в корневой сборке); здесь запускаются они.
tasks.named<Test>("postgresTest") {
    withRoleWorkspaceFixtureClasspaths()
}

tasks.register<Test>("postgresMigrationTest") {
    description = "Runs PostgreSQL migration tests"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    filter {
        postgresMigrationTests.forEach { includeTestsMatching("*.$it") }
    }
    maxParallelForks = 1
}

val skipFrontend = providers.gradleProperty("skipFrontend").map(String::toBoolean).getOrElse(false)
val frontendDir = rootProject.layout.projectDirectory.dir("../frontend")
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
        resources.srcDir(rootProject.layout.projectDirectory.dir("app-resources"))
        resources.srcDir(rootProject.tasks.named("generateBuildInfo"))
    }
}

val e2e by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}

tasks.named<Copy>(e2e.processResourcesTaskName) {
    from(rootProject.file("../testing/e2e/fixtures/assistant-acp.cjs"))
}

configurations[e2e.implementationConfigurationName].extendsFrom(configurations.implementation.get())
configurations[e2e.runtimeOnlyConfigurationName].extendsFrom(configurations.runtimeOnly.get())

dependencies {
    add(e2e.implementationConfigurationName, project(":modules:configuration"))
    add(e2e.implementationConfigurationName, project(":modules:runtime-settings"))
    testImplementation(e2e.output)
}

tasks.register<BootRun>("bootRunE2e") {
    description = "Runs the standalone application with the isolated E2E profile"
    group = "application"
    mainClass.set("ru.hgd.sdlc.bootstrap.E2eApplication")
    classpath = e2e.runtimeClasspath
}

springBoot {
    mainClass.set("ru.hgd.sdlc.bootstrap.HgdSdlcApplication")
}

tasks.named<Jar>("jar") {
    enabled = false
}

tasks.named<BootJar>("bootJar") {
    archiveBaseName.set(rootProject.name)
    manifest.attributes(
        "Implementation-Title" to rootProject.name,
        "Implementation-Version" to project.version.toString(),
    )
    if (!skipFrontend) {
        dependsOn(copyFrontendDist)
        from(generatedFrontendStaticDir) {
            into("BOOT-INF/classes/static")
        }
    }
}

tasks.withType<BootRun>().configureEach {
    workingDir = rootProject.projectDir
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
}

tasks.named<BootRun>("bootRunE2e") {
    systemProperty("spring.profiles.active", "e2e")
}

tasks.named<BootRun>("bootRun") {
    val activeProfiles = System.getProperty("spring.profiles.active")?.takeIf { it.isNotBlank() }
        ?: System.getenv("SPRING_PROFILES_ACTIVE")?.takeIf { it.isNotBlank() }
        ?: "local,postgres"
    systemProperty("spring.profiles.active", activeProfiles)
}

// Производительность журнала действий на настоящей PostgreSQL в роли отдельной базы аудита.
// В общий прогон не входит: нужны Docker и несколько минут; отчёт — audit-performance/report.md.
tasks.register<Test>("auditPerformanceTest") {
    description = "Measures the user activity journal write and read performance against PostgreSQL"
    // По умолчанию 7 000 событий записи, -PauditLight=false включает 112 000.
    systemProperty("audit.performance.light", providers.gradleProperty("auditLight").getOrElse("true"))
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    workingDir = rootProject.projectDir
    useJUnitPlatform()
    // общий блок тестов исключает замер из обычного прогона: здесь он исключён быть не должен
    filter.setExcludePatterns(*(filter.excludePatterns - "*.UserActivityJournalPerformanceTest").toTypedArray())
    filter {
        includeTestsMatching("*.UserActivityJournalPerformanceTest")
    }
    maxParallelForks = 1
}

// Адаптеры журнала действий в Kafka на настоящем брокере: площадка пишет в топик,
// читатель кладёт прочитанное в базу.
tasks.register<Test>("auditKafkaTest") {
    description = "Runs the user activity journal Kafka adapters against a real broker"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    workingDir = rootProject.projectDir
    useJUnitPlatform()
    filter {
        includeTestsMatching("*.UserActivityKafkaRoundTripTest*")
        includeTestsMatching("*.*UserActivityKafkaJdbcEquivalenceTest")
    }
    maxParallelForks = 1
}
