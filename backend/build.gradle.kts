import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import org.springframework.boot.gradle.plugin.SpringBootPlugin
import org.springframework.boot.gradle.tasks.bundling.BootJar
import org.springframework.boot.gradle.tasks.run.BootRun

plugins {
    base
    id("org.springframework.boot") version "3.3.0" apply false
    id("io.spring.dependency-management") version "1.1.5" apply false
}

group = "ru.hgd"
version = "0.0.1-SNAPSHOT"

val testcontainersBom = "org.testcontainers:testcontainers-bom:1.21.4"
val allowedModuleDependencies = mapOf(
    ":database-schema" to emptySet<String>(),
    ":shared-kernel" to emptySet<String>(),
    ":modules:identity" to setOf(":shared-kernel"),
    ":modules:assistant" to setOf(":shared-kernel", ":modules:identity"),
    ":modules:projects" to setOf(":shared-kernel", ":modules:identity"),
    ":modules:integrations" to setOf(":shared-kernel", ":modules:identity"),
    ":modules:catalog" to setOf(":shared-kernel", ":modules:identity", ":modules:projects", ":modules:integrations"),
    ":modules:catalog:authoring" to setOf(":shared-kernel", ":modules:identity", ":modules:projects", ":modules:integrations", ":modules:catalog"),
    ":modules:notifications-api" to emptySet<String>(),
    ":modules:analytics-api" to emptySet<String>(),
    ":modules:notifications" to setOf(":shared-kernel", ":modules:notifications-api"),
    ":modules:analytics" to setOf(":shared-kernel", ":modules:analytics-api"),
    ":modules:analytics-metrics" to setOf(":shared-kernel", ":modules:analytics-api"),
    ":modules:evaluation" to setOf(":shared-kernel", ":modules:identity"),
    ":modules:scheduling:receiver" to setOf(":shared-kernel", ":modules:analytics-api"),
    ":modules:configuration" to emptySet<String>(),
    ":modules:orchestration-api" to setOf(":shared-kernel"),
    ":modules:orchestration" to setOf(":shared-kernel", ":modules:identity", ":modules:projects", ":modules:integrations", ":modules:catalog", ":modules:configuration", ":modules:orchestration-api", ":modules:notifications-api", ":modules:analytics-api", ":modules:evaluation", ":modules:scheduling:receiver"),
    ":modules:http-streaming" to emptySet<String>(),
    ":modules:runtime-settings" to setOf(":modules:orchestration", ":modules:assistant", ":shared-kernel", ":modules:identity", ":modules:projects", ":modules:integrations", ":modules:catalog", ":modules:configuration", ":modules:orchestration-api", ":modules:notifications-api", ":modules:analytics-api", ":modules:evaluation", ":modules:scheduling:receiver"),
    ":modules:evaluation:workflow" to setOf(":shared-kernel", ":modules:identity", ":modules:projects", ":modules:integrations", ":modules:catalog", ":modules:configuration", ":modules:orchestration-api", ":modules:notifications-api", ":modules:analytics-api", ":modules:evaluation", ":modules:scheduling:receiver", ":modules:orchestration"),
    ":modules:analytics:observability" to setOf(":modules:orchestration", ":modules:http-streaming", ":shared-kernel", ":modules:identity", ":modules:projects", ":modules:integrations", ":modules:catalog", ":modules:configuration", ":modules:orchestration-api", ":modules:notifications-api", ":modules:analytics-api", ":modules:evaluation", ":modules:scheduling:receiver"),
    ":runtime-composition" to setOf(":database-schema", ":shared-kernel", ":modules:identity", ":modules:projects", ":modules:integrations", ":modules:catalog", ":modules:notifications-api", ":modules:analytics-api", ":modules:evaluation", ":modules:assistant", ":modules:scheduling:receiver", ":modules:configuration", ":modules:orchestration-api", ":modules:orchestration", ":modules:http-streaming", ":modules:runtime-settings", ":modules:evaluation:workflow", ":modules:analytics:observability"),
    ":control-plane" to setOf(":database-schema", ":runtime-composition", ":event-stream", ":modules:scheduling", ":shared-kernel", ":modules:identity", ":modules:projects", ":modules:integrations", ":modules:catalog", ":modules:catalog:authoring", ":modules:notifications-api", ":modules:analytics-api", ":modules:notifications", ":modules:analytics", ":modules:analytics-metrics", ":modules:evaluation", ":modules:assistant", ":modules:scheduling:receiver", ":modules:configuration", ":modules:orchestration-api", ":modules:orchestration", ":modules:http-streaming", ":modules:runtime-settings", ":modules:evaluation:workflow", ":modules:analytics:observability"),
    ":event-stream" to setOf(":modules:orchestration-api", ":modules:http-streaming", ":modules:assistant", ":shared-kernel", ":modules:identity"),
    ":modules:scheduling" to setOf(":modules:scheduling:receiver", ":modules:analytics-api"),
    ":modules:orchestration:execution" to setOf(":modules:orchestration", ":shared-kernel", ":modules:identity", ":modules:projects", ":modules:integrations", ":modules:catalog", ":modules:configuration", ":modules:orchestration-api", ":modules:notifications-api", ":modules:analytics-api", ":modules:evaluation", ":modules:scheduling:receiver"),
    ":modules:evaluation:execution" to setOf(":modules:evaluation:workflow", ":modules:orchestration:execution", ":shared-kernel", ":modules:identity", ":modules:projects", ":modules:integrations", ":modules:catalog", ":modules:configuration", ":modules:orchestration-api", ":modules:notifications-api", ":modules:analytics-api", ":modules:evaluation", ":modules:scheduling:receiver", ":modules:orchestration"),
    ":worker" to setOf(":database-schema", ":modules:orchestration:execution", ":runtime-composition", ":shared-kernel", ":modules:identity", ":modules:projects", ":modules:integrations", ":modules:catalog", ":modules:notifications-api", ":modules:analytics-api", ":modules:notifications", ":modules:analytics-metrics", ":modules:evaluation", ":modules:assistant", ":modules:scheduling:receiver", ":modules:configuration", ":modules:orchestration-api", ":modules:orchestration", ":modules:http-streaming", ":modules:runtime-settings", ":modules:evaluation:workflow", ":modules:analytics:observability", ":modules:evaluation:execution"),
    ":standalone" to setOf(":database-schema", ":modules:orchestration:execution", ":runtime-composition", ":control-plane", ":worker", ":event-stream", ":modules:scheduling", ":shared-kernel", ":modules:identity", ":modules:projects", ":modules:integrations", ":modules:catalog", ":modules:catalog:authoring", ":modules:notifications-api", ":modules:analytics-api", ":modules:notifications", ":modules:analytics", ":modules:analytics-metrics", ":modules:evaluation", ":modules:assistant", ":modules:scheduling:receiver", ":modules:configuration", ":modules:orchestration-api", ":modules:orchestration", ":modules:http-streaming", ":modules:runtime-settings", ":modules:evaluation:workflow", ":modules:analytics:observability", ":modules:evaluation:execution"),
)
val allowedRuntimeModuleDependencies = mapOf(
    ":modules:scheduling" to setOf(":shared-kernel"),
)
val allowedTestModuleDependencies = mapOf(
    ":modules:scheduling" to setOf(":database-schema"),
    ":modules:notifications" to setOf(":database-schema"),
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
        if (module.name != "standalone") {
            // Standalone already gets the shared application config through its main source set.
            extensions.configure<SourceSetContainer> {
                named("test") {
                    resources.srcDir(rootProject.layout.projectDirectory.dir("app-resources"))
                }
            }
        }
        tasks.withType<JavaCompile>().configureEach {
            options.compilerArgs.add("-parameters")
            options.encoding = "UTF-8"
        }
        tasks.withType<Test>().configureEach {
            configureBackendTest()
        }
    }

    val modulePath = module.path
    if (modulePath == ":modules") return@subprojects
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
                val runtimeDependencies = if (classpath.contains("runtime", ignoreCase = true)) {
                    allowedRuntimeModuleDependencies[modulePath].orEmpty()
                } else emptySet()
                val testDependencies = if (classpath.startsWith("test")) {
                    allowedTestModuleDependencies[modulePath].orEmpty()
                } else emptySet()
                val expected = allowed + runtimeDependencies + testDependencies
                check(actual == expected) {
                    "$modulePath/$classpath: expected project dependencies $expected, got $actual"
                }
            }
        }
    }
}

val verifyBackendModuleGraph by tasks.registering {
    group = "verification"
    description = "Verifies resolved backend module dependencies on the main and test classpaths"
    dependsOn(allowedModuleDependencies.keys.filter { it != ":modules" }.map { "$it:verifyBackendModuleGraph" })
}
tasks.named("check") {
    dependsOn(verifyBackendModuleGraph)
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
        "hgsdlc.test.native-postgres.username",
        "hgsdlc.test.s5.volume-root").forEach { key ->
        System.getProperty(key)?.let { systemProperty(key, it) }
    }
    System.getProperty("runtime.snapshot.update")?.let { systemProperty("runtime.snapshot.update", it) }
}

val generatedBuildInfoDir = layout.buildDirectory.dir("generated/resources")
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

configure(listOf(project(":control-plane"), project(":worker"))) {
    val artifactName = "hgsdlc-$name"
    val appResources = rootProject.layout.projectDirectory.dir("app-resources")

    pluginManager.withPlugin("org.springframework.boot") {
        tasks.named<Jar>("jar") {
            archiveClassifier.set("")
        }
        tasks.named<BootRun>("bootRun") {
            classpath(appResources)
        }
        tasks.named<BootJar>("bootJar") {
            archiveFileName.set("$artifactName.jar")
            manifest.attributes(
                "Implementation-Title" to artifactName,
                "Implementation-Version" to project.version.toString(),
            )
            from(appResources) {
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

tasks.register("test") {
    group = "verification"
    description = "Runs tests in all backend modules"
    dependsOn(allowedModuleDependencies.keys.filter { it != ":modules" }.map { "$it:test" })
}

listOf("bootRun", "bootJar", "postgresMigrationTest").forEach { taskName ->
    tasks.register(taskName) {
        dependsOn(":standalone:$taskName")
    }
}
