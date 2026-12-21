import org.gradle.api.artifacts.ProjectDependency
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
val expectedDirectDependencies: Map<String, Map<String, Set<String>>> = mapOf(
    ":control-plane" to mapOf(
        "implementation" to setOf(
            ":event-stream", ":modules:analytics", ":modules:analytics-api", ":modules:analytics-metrics",
            ":modules:analytics:observability", ":modules:assistant", ":modules:catalog",
            ":modules:catalog:authoring", ":modules:configuration", ":modules:evaluation",
            ":modules:evaluation:workflow", ":modules:http-streaming", ":modules:identity",
            ":modules:integrations", ":modules:notifications", ":modules:notifications-api",
            ":modules:orchestration", ":modules:orchestration-api", ":modules:projects",
            ":modules:runtime-settings", ":modules:scheduling", ":modules:scheduling:receiver",
            ":modules:user-activity-api", ":modules:user-activity",
            ":runtime-composition", ":shared-kernel",
        ),
    ),
    ":database-schema" to emptyMap(),
    ":event-stream" to mapOf(
        "api" to setOf(
            ":modules:orchestration-api",
        ),
        "implementation" to setOf(
            ":modules:assistant", ":modules:http-streaming",
        ),
    ),
    ":modules:analytics" to mapOf(
        "api" to setOf(
            ":modules:analytics-api",
        ),
        "implementation" to setOf(
            ":shared-kernel",
        ),
    ),
    ":modules:analytics:observability" to mapOf(
        "api" to setOf(
            ":modules:analytics-api", ":modules:orchestration-api",
        ),
        "implementation" to setOf(
            ":modules:http-streaming", ":shared-kernel",
        ),
    ),
    ":modules:analytics-api" to emptyMap(),
    ":modules:analytics-metrics" to mapOf(
        "implementation" to setOf(
            ":modules:analytics-api", ":shared-kernel",
        ),
    ),
    ":modules:assistant" to mapOf(
        "api" to setOf(
            ":modules:identity", ":shared-kernel",
        ),
        "implementation" to setOf(
            ":modules:user-activity-api",
        ),
    ),
    ":modules:catalog:authoring" to mapOf(
        "implementation" to setOf(
            ":modules:catalog", ":modules:integrations", ":shared-kernel",
        ),
    ),
    ":modules:catalog" to mapOf(
        "api" to setOf(
            ":modules:identity", ":modules:integrations", ":shared-kernel",
        ),
        "implementation" to setOf(
            ":modules:projects",
        ),
    ),
    ":modules:configuration" to emptyMap(),
    ":modules:evaluation" to mapOf(
        "implementation" to setOf(
            ":modules:identity", ":shared-kernel",
        ),
    ),
    ":modules:evaluation:execution" to mapOf(
        "implementation" to setOf(
            ":modules:evaluation", ":modules:evaluation:workflow", ":modules:identity", ":modules:orchestration",
            ":modules:orchestration-api", ":modules:orchestration:execution", ":modules:projects",
            ":modules:scheduling:receiver", ":shared-kernel",
        ),
    ),
    ":modules:evaluation:workflow" to mapOf(
        "api" to setOf(
            ":modules:evaluation", ":modules:orchestration-api",
        ),
        "implementation" to setOf(
            ":modules:catalog", ":modules:identity", ":modules:orchestration", ":modules:projects",
            ":shared-kernel",
        ),
    ),
    ":modules:http-streaming" to emptyMap(),
    ":modules:identity" to mapOf(
        "implementation" to setOf(
            ":modules:user-activity-api", ":shared-kernel",
        ),
    ),
    ":modules:integrations" to mapOf(
        "api" to setOf(
            ":modules:identity", ":shared-kernel",
        ),
        "implementation" to setOf(
            ":modules:user-activity-api",
        ),
    ),
    ":modules:notifications" to mapOf(
        "implementation" to setOf(
            ":modules:notifications-api", ":modules:user-activity-api", ":shared-kernel",
        ),
        "testImplementation" to setOf(
            ":database-schema",
        ),
    ),
    ":modules:notifications-api" to emptyMap(),
    ":modules:orchestration" to mapOf(
        "api" to setOf(
            ":modules:analytics-api", ":modules:catalog", ":modules:configuration", ":modules:evaluation",
            ":modules:identity", ":modules:integrations",
            ":modules:orchestration-api", ":modules:projects", ":modules:scheduling:receiver", ":shared-kernel",
        ),
        "implementation" to setOf(
            ":modules:notifications-api", ":modules:user-activity-api",
        ),
    ),
    ":modules:orchestration:execution" to mapOf(
        "implementation" to setOf(
            ":modules:catalog", ":modules:configuration", ":modules:evaluation", ":modules:identity",
            ":modules:integrations", ":modules:notifications-api", ":modules:orchestration", ":modules:orchestration-api",
            ":modules:projects", ":modules:scheduling:receiver", ":modules:user-activity-api", ":shared-kernel",
        ),
    ),
    ":modules:orchestration-api" to mapOf(
        "implementation" to setOf(
            ":shared-kernel",
        ),
    ),
    ":modules:projects" to mapOf(
        "api" to setOf(
            ":modules:identity", ":shared-kernel",
        ),
    ),
    ":modules:runtime-settings" to mapOf(
        "api" to setOf(
            ":modules:analytics-api", ":modules:assistant", ":modules:configuration", ":modules:orchestration",
        ),
        "implementation" to setOf(
            ":modules:catalog", ":modules:integrations", ":modules:orchestration-api", ":modules:projects", ":shared-kernel",
        ),
    ),
    ":modules:scheduling" to mapOf(
        "implementation" to setOf(
            ":modules:analytics-api", ":modules:scheduling:receiver",
        ),
        "testImplementation" to setOf(
            ":database-schema",
        ),
    ),
    ":modules:scheduling:receiver" to mapOf(
        "api" to setOf(
            ":modules:analytics-api",
        ),
        "implementation" to setOf(
            ":shared-kernel",
        ),
    ),
    ":runtime-composition" to mapOf(
        "api" to setOf(
            ":modules:analytics-api",
        ),
        "implementation" to setOf(
            ":modules:analytics:observability", ":modules:assistant", ":modules:catalog",
            ":modules:configuration", ":modules:evaluation", ":modules:evaluation:workflow", ":modules:identity",
            ":modules:integrations", ":modules:notifications-api", ":modules:orchestration", ":modules:orchestration-api", ":modules:projects",
            ":modules:runtime-settings", ":modules:scheduling:receiver", ":modules:user-activity-api",
            ":modules:user-activity", ":shared-kernel",
        ),
        "runtimeOnly" to setOf(
            ":database-schema",
        ),
    ),
    ":shared-kernel" to emptyMap(),
    ":standalone" to mapOf(
        "implementation" to setOf(
            ":control-plane", ":modules:identity", ":modules:orchestration", ":modules:orchestration-api",
            ":modules:orchestration:execution", ":runtime-composition", ":shared-kernel", ":worker",
        ),
        "testImplementation" to setOf(
            ":event-stream", ":modules:analytics", ":modules:analytics-api", ":modules:analytics-metrics",
            ":modules:analytics:observability", ":modules:assistant", ":modules:catalog",
            ":modules:catalog:authoring", ":modules:configuration", ":modules:evaluation",
            ":modules:evaluation:execution", ":modules:evaluation:workflow", ":modules:integrations",
            ":modules:notifications", ":modules:notifications-api", ":modules:projects",
            ":modules:runtime-settings", ":modules:scheduling", ":modules:scheduling:receiver",
            ":modules:user-activity-api", ":modules:user-activity",
        ),
        "testRuntimeOnly" to setOf(
            ":database-schema",
        ),
        "e2eImplementation" to setOf(
            ":modules:configuration", ":modules:runtime-settings",
        ),
    ),
    ":modules:user-activity" to mapOf(
        "api" to setOf(
            ":modules:user-activity-api",
        ),
        "implementation" to setOf(
            ":modules:assistant", ":modules:configuration", ":modules:identity", ":modules:orchestration",
            ":modules:runtime-settings", ":shared-kernel",
        ),
        "testImplementation" to setOf(
            ":database-schema",
        ),
    ),
    ":modules:user-activity-api" to mapOf(
        "implementation" to setOf(
            ":shared-kernel",
        ),
    ),
    ":worker" to mapOf(
        "implementation" to setOf(
            ":modules:analytics-api", ":modules:analytics-metrics", ":modules:analytics:observability",
            ":modules:assistant", ":modules:catalog", ":modules:configuration", ":modules:evaluation",
            ":modules:evaluation:execution", ":modules:evaluation:workflow", ":modules:identity",
            ":modules:integrations", ":modules:notifications", ":modules:orchestration",
            ":modules:orchestration-api", ":modules:orchestration:execution", ":modules:projects",
            ":modules:runtime-settings", ":modules:scheduling:receiver", ":runtime-composition", ":shared-kernel",
        ),
        "testImplementation" to setOf(
            ":modules:notifications-api",
        ),
        "testRuntimeOnly" to setOf(
            ":database-schema",
        ),
    ),
)

// Model the Java library variants and the explicitly inherited Standalone E2E scopes.
// This expectation is independent of the declarations and resolution of the build under verification.
val moduleClasspaths = listOf(
    "compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath",
)

fun declaredProjects(modulePath: String, scopes: Set<String>): Set<String> =
    expectedDirectDependencies.getValue(modulePath)
        .filterKeys { it in scopes }.values.flatten().toSet()

fun verifyAcyclicProductionGraph() {
    val productionScopes = setOf("api", "implementation", "compileOnly", "compileOnlyApi", "runtimeOnly")
    val visited = mutableSetOf<String>()
    val path = linkedSetOf<String>()

    fun visit(module: String) {
        check(module !in path) {
            "Production project dependency cycle: ${(path.dropWhile { it != module } + module).joinToString(" -> ")}"
        }
        if (!visited.add(module)) return
        path.add(module)
        declaredProjects(module, productionScopes).forEach(::visit)
        path.remove(module)
    }

    expectedDirectDependencies.keys.forEach(::visit)
}

fun expectedResolvedProjects(modulePath: String, classpath: String): Set<String> {
    val mainScopes = setOf("api", "implementation")
    val rootScopes = mainScopes + when (classpath) {
        "compileClasspath" -> setOf("compileOnly", "compileOnlyApi")
        "runtimeClasspath" -> setOf("runtimeOnly")
        "testCompileClasspath" -> setOf("compileOnlyApi", "testImplementation", "testCompileOnly")
        "testRuntimeClasspath" -> setOf("runtimeOnly", "testImplementation", "testRuntimeOnly")
        "e2eCompileClasspath" -> setOf("e2eImplementation", "e2eCompileOnly")
        "e2eRuntimeClasspath" -> setOf("runtimeOnly", "e2eImplementation", "e2eRuntimeOnly")
        else -> error("Unknown backend classpath $classpath")
    }
    val producerScopes = if (classpath.endsWith("runtimeClasspath", ignoreCase = true)) {
        setOf("api", "implementation", "runtimeOnly")
    } else {
        setOf("api", "compileOnlyApi")
    }
    val resolved = mutableSetOf<String>()
    val pending = ArrayDeque(declaredProjects(modulePath, rootScopes))
    while (pending.isNotEmpty()) {
        val dependency = pending.removeFirst()
        if (resolved.add(dependency)) {
            pending.addAll(declaredProjects(dependency, producerScopes))
        }
    }
    return resolved - modulePath
}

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
    val expectedDirect = expectedDirectDependencies.getValue(modulePath)
    tasks.register("verifyBackendModuleGraph") {
        doLast {
            val declared = module.configurations.mapNotNull { configuration ->
                // dependencies is local to this configuration; allDependencies also includes inherited scopes.
                val projects = configuration.dependencies.withType(ProjectDependency::class.java)
                    .map { it.dependencyProject.path }.toSet()
                if (projects.isEmpty()) null else configuration.name to projects
            }.toMap()
            check(declared == expectedDirect) {
                "$modulePath: expected direct project dependencies by scope $expectedDirect, got $declared"
            }
            val classpaths = if (modulePath == ":standalone") {
                moduleClasspaths + listOf("e2eCompileClasspath", "e2eRuntimeClasspath")
            } else moduleClasspaths
            classpaths.forEach { classpath ->
                val resolution = module.configurations.getByName(classpath).incoming.resolutionResult
                val unresolved = resolution.allDependencies.filterIsInstance<UnresolvedDependencyResult>()
                check(unresolved.isEmpty()) {
                    "$modulePath/$classpath has unresolved dependencies: ${unresolved.joinToString { it.attempted.displayName }}"
                }
                val actual = resolution.allComponents
                    .mapNotNull { (it.id as? ProjectComponentIdentifier)?.projectPath }
                    .toSet() - modulePath
                val expected = expectedResolvedProjects(modulePath, classpath)
                check(actual == expected) {
                    "$modulePath/$classpath: expected project dependencies $expected, got $actual"
                }
                if (modulePath == ":modules:analytics:observability" && classpath in setOf("compileClasspath", "runtimeClasspath")) {
                    check(":modules:orchestration" !in actual) {
                        "$modulePath/$classpath must use only Orchestration API contracts"
                    }
                }
            }
        }
    }
}

val verifyBackendModuleGraph by tasks.registering {
    group = "verification"
    description = "Verifies direct and resolved backend module dependencies on main, test and E2E classpaths"
    dependsOn(expectedDirectDependencies.keys.map { "$it:verifyBackendModuleGraph" })
    // The per-module tasks first prove that actual declarations match the expected graph.
    doLast { verifyAcyclicProductionGraph() }
}
tasks.named("check") {
    dependsOn(verifyBackendModuleGraph)
}

// These run in the backend-postgres-migration CI job; the plain test task skips them on demand
// (-PskipPostgresGateTests) so the suite is not paid for twice.
val postgresGateTests = listOf(
    "WorkerSplitOwnerHttpPostgresTest",
    "OwnedExternalGateCallbackPostgresTest",
    "RunScheduleSchedulerPostgresTest",
    "WorkerModelCatalogPostgresTest",
    "OwnedRunStopPostgresTest",
    "ApiRolePostgresTest",
    "WorkerRolePostgresTest",
    "SchedulerJournalPostgresTest",
    "SchedulerRecoveryPostgresTest",
    "PostgresNotificationReceiverTest",
)

fun Test.configureBackendTest() {
    useJUnitPlatform()
    // Сьют плоский (2747 тестов, топ-12 занимают 11% времени), поэтому форки дают
    // честное ~N× ускорение. Живых данных в форке 0.3-0.7G (замер после полной сборки мусора),
    // а RSS равен выделенному heap: 2g → ~3.3G на форк, 1024m → ~1.7G при том же времени.
    // Поэтому профиль раннера задаёт и то, и другое через runner.envs.
    maxParallelForks = System.getenv("HGSDLC_TEST_FORKS")?.toIntOrNull()?.takeIf { it in 1..32 } ?: 2
    maxHeapSize = System.getenv("HGSDLC_TEST_HEAP")?.takeIf { it.matches(Regex("\\d+[kmgKMG]?")) } ?: "2g"
    // glibc заводит до 8 арен malloc на ядро; на 90 потоках форка это ~0.6G RSS вне учёта JVM.
    environment("MALLOC_ARENA_MAX", "2")
    if (project.hasProperty("skipPostgresGateTests")) {
        postgresGateTests.forEach { exclude("**/$it.class") }
    }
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
    dependsOn(expectedDirectDependencies.keys.map { "$it:test" })
}

listOf("bootRun", "bootJar", "postgresMigrationTest").forEach { taskName ->
    tasks.register(taskName) {
        dependsOn(":standalone:$taskName")
    }
}
