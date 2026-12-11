import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import org.springframework.boot.gradle.plugin.SpringBootPlugin
import org.springframework.boot.gradle.tasks.bundling.BootJar
import org.springframework.boot.gradle.tasks.run.BootRun
import java.io.File

plugins {
    java
    id("org.springframework.boot") version "3.3.0"
    id("io.spring.dependency-management") version "1.1.5"
}

group = "ru.hgd"
version = "0.0.1-SNAPSHOT"

val testcontainersBom = "org.testcontainers:testcontainers-bom:1.21.4"
val allowedModuleDependencies = mapOf(
    ":core" to emptySet<String>(),
    ":api" to setOf(":core"),
    ":worker" to setOf(":core"),
)
val moduleClasspaths = listOf(
    "compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath",
)

subprojects {
    group = rootProject.group
    version = rootProject.version

    val module = this
    pluginManager.withPlugin("java-library") {
        extensions.configure<JavaPluginExtension> {
            toolchain {
                languageVersion = JavaLanguageVersion.of(21)
            }
        }
        repositories {
            mavenCentral()
        }
        dependencies {
            add("implementation", platform(SpringBootPlugin.BOM_COORDINATES))
            add("testImplementation", platform(testcontainersBom))
            add("testImplementation", "org.junit.jupiter:junit-jupiter")
            add("testRuntimeOnly", "org.junit.platform:junit-platform-launcher")
        }
        tasks.withType<JavaCompile>().configureEach {
            options.compilerArgs.add("-parameters")
            options.encoding = "UTF-8"
        }
        tasks.withType<Test>().configureEach {
            configureBackendTest()
        }

        if (module.path == ":api" || module.path == ":worker") {
            val role = module.name
            val roleTestClasspath = extensions.getByType<SourceSetContainer>().getByName("test").runtimeClasspath
            rootProject.tasks.named<Test>("test") {
                dependsOn(":$role:testClasses")
                inputs.files(roleTestClasspath).withPropertyName("${role}WorkspaceFixtureClasspath")
                    .withNormalizer(ClasspathNormalizer::class.java)
                doFirst {
                    systemProperty("hgsdlc.test.workspace.$role.classpath", roleTestClasspath.asPath)
                }
            }
        }
    }

    val modulePath = module.path
    val allowed = allowedModuleDependencies.getValue(modulePath)
    tasks.register("verifyBackendModuleGraph") {
        doLast {
            moduleClasspaths.forEach { classpath ->
                val resolution = module.configurations.getByName(classpath).incoming.resolutionResult
                val unresolved = resolution.allDependencies.filterIsInstance<UnresolvedDependencyResult>()
                check(unresolved.isEmpty()) {
                    "$modulePath/$classpath has unresolved dependencies: ${unresolved.joinToString { it.attempted.displayName }}"
                }
                val actual = resolution.allComponents
                    .mapNotNull { (it.id as? ProjectComponentIdentifier)?.projectPath }
                    .toSet() - modulePath
                check(actual == allowed) {
                    "$modulePath/$classpath: expected project dependencies $allowed, got $actual"
                }
            }
        }
    }
}

val verifyBackendModuleGraph by tasks.registering {
    group = "verification"
    description = "Verifies resolved backend module dependencies on the main and test classpaths"
    dependsOn(allowedModuleDependencies.keys.map { "$it:verifyBackendModuleGraph" })
}
tasks.named("check") {
    dependsOn(verifyBackendModuleGraph)
}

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
    implementation(project(":core"))
    implementation(project(":api"))
    implementation(project(":worker"))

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

    // OIDC resource server: JWT-валидация внешнего IdP (nimbus-jose-jwt, spring-security-oauth2-jose)
    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")

    // Testing
    testImplementation("org.apache.poi:poi:5.5.1")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("com.tngtech.archunit:archunit-junit5:1.3.0")
    testImplementation("org.liquibase:liquibase-core")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

dependencyManagement {
    imports {
        mavenBom(testcontainersBom)
    }
}

tasks.withType<Test>().configureEach {
    configureBackendTest()
}

fun Test.configureBackendTest() {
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
    listOf("hgsdlc.process-supervisor.path", "hgsdlc.test.native-postgres.url",
        "hgsdlc.test.native-postgres.username", "hgsdlc.worker.previous-writer-proof-directory",
        "hgsdlc.test.s5.volume-root").forEach { key ->
        System.getProperty(key)?.let { systemProperty(key, it) }
    }
    System.getProperty("runtime.snapshot.update")?.let { systemProperty("runtime.snapshot.update", it) }
}

tasks.named<Test>("test") {
    exclude("**/ExternalAdapterProjectMigrationPostgresTest.class")
    exclude("**/RunExecutionColumnCleanupPostgresTest.class")
    exclude("**/WorkerExecutionV2MigrationPostgresTest.class")
    doFirst {
        systemProperty("hgsdlc.test.workspace.launch-worker.classpath", classpath.asPath)
    }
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
        includeTestsMatching("*.RunExecutionColumnCleanupPostgresTest")
        includeTestsMatching("*.WorkerExecutionV2MigrationPostgresTest")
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

val gitBuildCommit = providers.exec {
    commandLine("git", "rev-parse", "HEAD")
    isIgnoreExitValue = true
}.standardOutput.asText.map { it.trim().ifBlank { "unknown" } }
val buildCommit = providers.gradleProperty("buildCommit")
    .map(String::trim)
    .filter(String::isNotEmpty)
    .orElse(gitBuildCommit)

val generateBuildInfo by tasks.registering {
    inputs.property("buildCommit", buildCommit)
    outputs.dir(generatedBuildInfoDir)
    doLast {
        val commitSha = buildCommit.get()
        val buildInfoFile = generatedBuildInfoDir.get().file("build-info/application-build.properties").asFile
        buildInfoFile.parentFile.mkdirs()
        buildInfoFile.writeText(
            """
            build.commit=$commitSha
            build.commit.short=${commitSha.take(7)}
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

springBoot {
    mainClass.set("ru.hgd.sdlc.bootstrap.HgdSdlcApplication")
}

tasks.named<Jar>("jar") {
    enabled = false
}

tasks.named<BootJar>("bootJar") {
    manifest.attributes(
        "Implementation-Title" to project.name,
        "Implementation-Version" to project.version.toString(),
    )
    if (!skipFrontend) {
        dependsOn(copyFrontendDist)
        from(generatedFrontendStaticDir) {
            into("BOOT-INF/classes/static")
        }
    }
}

configure(listOf(project(":api"), project(":worker"))) {
    val artifactName = "hgsdlc-$name"

    pluginManager.withPlugin("org.springframework.boot") {
        tasks.named<Jar>("jar") {
            archiveClassifier.set("")
        }
        tasks.named<BootJar>("bootJar") {
            archiveFileName.set("$artifactName.jar")
            manifest.attributes(
                "Implementation-Title" to artifactName,
                "Implementation-Version" to project.version.toString(),
            )
            from(rootProject.layout.projectDirectory.dir("src/main/resources")) {
                include("application*.yml", "release-notes/app-release-notes.md")
                into("BOOT-INF/classes")
            }
            from(generateBuildInfo) {
                include("build-info/application-build.properties")
                into("BOOT-INF/classes")
            }
        }
    }
}

tasks.withType<BootRun> {
    val activeProfiles = System.getProperty("spring.profiles.active")?.takeIf { it.isNotBlank() }
        ?: System.getenv("SPRING_PROFILES_ACTIVE")?.takeIf { it.isNotBlank() }
        ?: "local,postgres"
    systemProperty("spring.profiles.active", activeProfiles)
}
