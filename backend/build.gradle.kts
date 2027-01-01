import com.sun.management.OperatingSystemMXBean
import org.gradle.api.Action
import org.gradle.api.logging.Logger
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import org.gradle.api.file.FileCollection
import org.gradle.api.file.FileTree
import org.gradle.api.file.FileVisitDetails
import org.gradle.api.file.FileVisitor
import org.gradle.api.provider.Provider
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.services.BuildServiceSpec
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestResult
import org.gradle.api.tasks.util.PatternFilterable
import org.springframework.boot.gradle.plugin.SpringBootPlugin
import org.springframework.boot.gradle.tasks.bundling.BootJar
import org.springframework.boot.gradle.tasks.run.BootRun
import java.io.File
import java.lang.management.ManagementFactory
import java.util.Properties

plugins {
    base
    id("org.springframework.boot") version "3.4.13" apply false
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
            ":modules:user-audit-api", ":modules:user-audit",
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
            ":shared-kernel",
        ),
    ),
    ":modules:integrations" to mapOf(
        "api" to setOf(
            ":modules:identity", ":shared-kernel",
        ),
    ),
    ":modules:notifications" to mapOf(
        "implementation" to setOf(
            ":modules:notifications-api", ":shared-kernel",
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
            ":modules:notifications-api",
        ),
    ),
    ":modules:orchestration:execution" to mapOf(
        "implementation" to setOf(
            ":modules:catalog", ":modules:configuration", ":modules:evaluation", ":modules:identity",
            ":modules:integrations", ":modules:notifications-api", ":modules:orchestration", ":modules:orchestration-api",
            ":modules:projects", ":modules:scheduling:receiver", ":shared-kernel",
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
            ":modules:runtime-settings", ":modules:scheduling:receiver", ":shared-kernel",
        ),
        "runtimeOnly" to setOf(
            ":database-schema",
        ),
    ),
    ":shared-kernel" to emptyMap(),
    ":standalone" to mapOf(
        "implementation" to setOf(
            ":control-plane", ":modules:identity", ":modules:orchestration", ":modules:orchestration-api",
            ":modules:orchestration:execution", ":runtime-composition", ":shared-kernel",
            ":worker",
        ),
        "testImplementation" to setOf(
            ":event-stream", ":modules:analytics", ":modules:analytics-api", ":modules:analytics-metrics",
            ":modules:analytics:observability", ":modules:assistant", ":modules:catalog",
            ":modules:catalog:authoring", ":modules:configuration", ":modules:evaluation",
            ":modules:evaluation:execution", ":modules:evaluation:workflow", ":modules:integrations",
            ":modules:notifications", ":modules:notifications-api", ":modules:projects",
            ":modules:runtime-settings", ":modules:scheduling", ":modules:scheduling:receiver",
            ":modules:user-audit-api", ":modules:user-audit", ":database-schema",
        ),
        "testRuntimeOnly" to setOf(
            ":database-schema",
        ),
        "e2eImplementation" to setOf(
            ":modules:configuration", ":modules:runtime-settings",
        ),
    ),
    ":modules:user-audit" to mapOf(
        "api" to setOf(
            ":modules:user-audit-api",
        ),
        "implementation" to setOf(
            ":modules:assistant", ":modules:identity", ":modules:orchestration",
            ":modules:runtime-settings", ":shared-kernel",
        ),
        "testImplementation" to setOf(
            ":database-schema",
        ),
    ),
    ":modules:user-audit-api" to mapOf(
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

// Классы, которым нужен Docker: они поднимают контейнер PostgreSQL (см. TestPostgres). Задача `test` их не запускает —
// она проходит без Docker; запускает их задача postgresTest (в CI — job backend-postgres-migration на раннере с Docker).
// Список ведётся по именам классов, как и раньше для десяти «гейтовых»; новые Docker-тесты добавляются сюда.
val postgresTests: Map<String, List<String>> = mapOf(
    ":control-plane" to listOf(
        "ApiAssistantModuleHttpTest", "ApiGateCommandHttpTest", "ApiModuleContextTest",
        "ApiRolePostgresTest", "ApiUserActivitySettingsClusterPostgresTest",
    ),
    ":event-stream" to listOf(
        "PostgresNotificationReceiverTest",
    ),
    ":modules:analytics" to listOf(
        "AnalyticsRunJdbcPostgresTest",
    ),
    ":modules:notifications" to listOf(
        "NotificationDeliveryPostgresTest",
    ),
    ":modules:orchestration" to listOf(
        "RunEventProjectionQueryTest", "RunPrObservationReaderTest",
    ),
    ":modules:scheduling" to listOf(
        "SchedulerJournalPostgresTest", "SchedulerRecoveryPostgresTest",
    ),
    ":runtime-composition" to listOf(
        "OwnedRunAdmissionContextPostgresTest", "OwnerPersistenceContextPostgresTest",
    ),
    ":modules:user-audit" to listOf(
        "UserActivityMigrationPostgresTest", "UserActivityWriterPostgresTest",
    ),
    ":standalone" to listOf(
        "ApiCatalogClusterPostgresTest", "ApiCatalogRepairPostgresTest", "ApiRoleContextTest",
        "ApiRoleHttpTest", "AssistantCleanupProducerPostgresTest", "AssistantPersonalChatMigrationPostgresTest",
        "AuditReadSelectionPostgresTest",
        "BenchmarkCommandReceiptsPostgresTest", "CatalogCommandFailoverPostgresTest", "CatalogOperationLeasePostgresTest",
        "CatalogPublicationGuardPostgresTest", "ExternalGateJournalPostgresTest", "ExternalGateOwnershipPostgresTest",
        "FailureSnapshotRetryIntegrationTest", "GateChatBindingPostgresTest", "GateConversationOwnerHttpTest",
        "InitialAdminBootstrapPostgresConcurrencyTest", "LegacyApiReceiptCompatibilityPostgresTest", "NotificationSchedulerPostgresTest",
        "OwnedCleanupAdmissionPostgresTest", "OwnedExternalGateCallbackPostgresTest", "OwnedRunCreationPostgresTest",
        "OwnedRunQueuePostgresTest", "OwnedRunStopPostgresTest", "OwnedStandaloneRuntimePostgresTest",
        "RoleCompositionInventoryTest", "RunArtifactReviewMigrationTest", "RunCreationPostgresTest",
        "RunEventWriterPostgresTest", "RunEventWriterStandalonePostgresTest", "RunListReadPostgresTest",
        "RunModelPreflightControllerTest", "RunRetentionSchedulerPostgresTest", "RunScheduleFailoverPostgresTest",
        "RunScheduleSchedulerPostgresTest", "RunStartFailurePostgresTest", "SchedulerDiagnosticsControllerTest",
        "WorkerBenchmarkPostgresTest", "WorkerBenchmarkReportPostgresTest", "WorkerCleanupPostgresTest",
        "WorkerModelCatalogPostgresTest", "WorkerObservabilityPostgresTest", "WorkerOwnerIoPostgresTest",
        "WorkerPartialRetentionPostgresTest", "WorkerRegistryPostgresTest", "WorkerSchemaApiBootstrapPostgresTest",
        "WorkerSettingsPostgresTest", "WorkerSplitOwnerHttpPostgresTest", "WorkerWorkspaceCleanupPostgresTest",
    ),
    ":worker" to listOf(
        "WorkerRolePostgresTest",
    ),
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
        // Фикстура общей PostgreSQL для Docker-тестов лежит в test fixtures модуля :database-schema
        // (src/testFixtures): тот же образ, тот же changelog, версии — из тех же BOM, что у тестов модулей.
        pluginManager.withPlugin("java-test-fixtures") {
            dependencies {
                add("testFixturesApi", platform(testcontainersBom))
                add("testFixturesApi", "org.testcontainers:postgresql")
                add("testFixturesApi", "org.junit.platform:junit-platform-launcher")
                add("testFixturesApi", "org.slf4j:slf4j-api")
                add("testFixturesImplementation", platform(SpringBootPlugin.BOM_COORDINATES))
                add("testFixturesImplementation", "org.liquibase:liquibase-core")
                add("testFixturesImplementation", "org.postgresql:postgresql")
            }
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
    postgresTests[modulePath]?.let { dockerTests ->
        // Без Docker эти классы лишь «тихо пропускаются»; в `test` их нет, чтобы прогон не зависел от демона.
        pluginManager.withPlugin("java-library") {
            tasks.named<Test>("test") {
                dockerTests.forEach { exclude("**/$it.class") }
            }
            // тот же класспут и те же откомпилированные классы, что у `test` (внутри замыкания задачи extensions — её собственные)
            val testSourceSet = extensions.getByType<SourceSetContainer>()["test"]
            tasks.register<Test>("postgresTest") {
                group = "verification"
                description = "Runs the tests that need a PostgreSQL container (Docker); the test task does not run them"
                testClassesDirs = testSourceSet.output.classesDirs
                classpath = testSourceSet.runtimeClasspath
                // те же форки по ресурсам машины и тот же порядок «дорогие классы вперёд», что у задачи test
                configureBackendTest()
                filter {
                    dockerTests.forEach { includeTestsMatching("*.$it") }
                }
            }
        }
    }
    tasks.register("verifyBackendModuleGraph") {
        doLast {
            val declared = module.configurations.mapNotNull { configuration ->
                // dependencies is local to this configuration; allDependencies also includes inherited scopes.
                // Зависимость модуля от самого себя — артефакт плагина java-test-fixtures (фикстуры видят свой main и test), не ребро графа.
                val projects = configuration.dependencies.withType(ProjectDependency::class.java)
                    .map { it.dependencyProject.path }.filter { it != modulePath }.toSet()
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

// ---------- Исполнение тестов: форки по ресурсам машины ----------

/** RAM машины в МБ (0, если система не отдаёт значение) и число ядер, доступных демону. */
val hostMemoryMb: Long = runCatching {
    (ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean).totalMemorySize shr 20
}.getOrDefault(0L)
val hostCores: Int = Runtime.getRuntime().availableProcessors()
val hostAvailableMemoryMb: Long? by lazy { availableMemoryMb() }

/**
 * Память, доступная прямо сейчас, в МБ (null, если узнать не удалось). Потолок по общей RAM не видит
 * запущенных IDE, браузера и Docker VM, а своп останавливает прогон сильнее, чем лишний форок ускоряет.
 */
fun availableMemoryMb(): Long? = runCatching {
    val bean = ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean
    if (System.getProperty("os.name").lowercase().contains("mac")) {
        // macOS отдаёт через MXBean только страницы free: остальное доступное лежит в inactive.
        val vmStat = ProcessBuilder("vm_stat").start().inputStream.bufferedReader().readText()
        val pageSize = Regex("page size of (\\d+) bytes").find(vmStat)?.groupValues?.get(1)?.toLongOrNull() ?: 16384L
        fun pages(name: String): Long =
            Regex("$name:\\s+(\\d+)\\.").find(vmStat)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        (pages("Pages free") + pages("Pages inactive") + pages("Pages speculative")) * pageSize shr 20
    } else {
        bean.freeMemorySize shr 20
    }
}.getOrNull()

// Не-куча тестового форка: потоки (до 0.3G на десятках Spring-контекстов), код, метапространство, GC
// (замер NMT на standalone-форке: 1.25G committed при занятой куче 0.6G).
val forkOverheadMb = 700L
// JVM форка с юнит-тестами модуля: пик 229 MB RSS на шести модулях; запас — под Spring-контексты отдельных модулей.
val narrowForkMb = 450L
// Совпадает с org.gradle.jvmargs в gradle.properties.
val daemonMb = 1536L
// Запас под память, которую сборка занимает сверх форков (компиляция, запуск JVM).
val safetyMarginMb = 1536L

/**
 * Куча по умолчанию. Живые данные самого standalone-форка 0.3–0.7G, поэтому 1024m не замедляет
 * прогон (замер: та же работа за 318 s против 324–352 s на 2g), а пик RSS форка падает с 2.4G до 1.6G:
 * на 16-гигабайтной машине с Docker VM два форка по 2g уходят в своп, и прогон замедляется в полтора раза.
 * ArchUnit нужен свой гигабайт поверх закэшированных контекстов — поэтому его классы идут в форках первыми
 * (см. classCost).
 */
fun defaultTestHeap(memoryMb: Long): String = when {
    memoryMb <= 0L -> "2g"
    memoryMb < 12 * 1024 -> "768m"
    memoryMb < 24 * 1024 -> "1024m"
    else -> "1536m"
}

fun heapToMb(size: String): Long {
    val suffix = size.last().lowercaseChar()
    if (suffix !in "kmg") return size.toLong() / (1024 * 1024)
    val value = size.dropLast(1).toLong()
    return when (suffix) {
        'k' -> value / 1024
        'm' -> value
        else -> value * 1024
    }
}

/**
 * Из 90% кучи вычитаем 100 МБ базовых данных и 450 МБ на большой запрос RuntimeControllerTest.
 * При загрузке нового контекста Spring старые ещё живут в кэше. В полном standalone-прогоне с 1 ГБ
 * на форк и восемью контекстами это приводило к OOM. Закладываем 75 МБ на контекст с запасом
 * на инициализацию (4 контекста на 1 ГБ). Для остальных задач сохраняем оценку 45 МБ.
 */
fun springContextCacheSize(heapMb: Long, contextMb: Int): Int =
    ((heapMb * 9 / 10 - 550) / contextMb).toInt().coerceIn(2, 32)

/**
 * Число широких форков. Тесты не загружают ядра: около половины времени форк ждёт (загрузка контекстов
 * Spring в @BeforeAll, настоящие таймеры, контейнеры), поэтому стена идёт по числу форков, пока хватает
 * памяти, а не ядер. Два потолка: общая RAM минус ОС с приложениями и Docker VM (35%, но не меньше 3G),
 * демон и полоса узких задач; и память, доступная сейчас, минус запас. Меньше двух форков не бывает:
 * это прежнее значение по умолчанию. Свободная машина 16G → 4 форка по 1024m, 8G → 2 по 768m.
 */
fun defaultTestForks(cores: Int, memoryMb: Long, availableMb: Long?, heapMb: Long): Int {
    if (memoryMb <= 0L) return 2
    val perForkMb = heapMb + forkOverheadMb
    val byTotal = (memoryMb - maxOf(3072L, memoryMb * 35 / 100) - daemonMb - 2 * narrowForkMb) / perForkMb
    val byAvailable = availableMb?.let { (it - safetyMarginMb) / perForkMb } ?: Long.MAX_VALUE
    return maxOf(2L, minOf(cores.toLong(), byTotal, byAvailable)).toInt()
}

val heapPattern = Regex("\\d+[kmgKMG]?")
// Свойство командной строки важнее переменной среды: профиль CI-раннера задаёт HGSDLC_TEST_FORKS и
// HGSDLC_TEST_HEAP, локальная настройка — -Phgsdlc.testForks=… / -Phgsdlc.testHeap=….
val testForksOverride: Int? = providers.gradleProperty("hgsdlc.testForks").orNull?.toIntOrNull()
    ?: System.getenv("HGSDLC_TEST_FORKS")?.toIntOrNull()?.takeIf { it in 1..32 }
val testHeap: String = (providers.gradleProperty("hgsdlc.testHeap").orNull
    ?: System.getenv("HGSDLC_TEST_HEAP")?.takeIf { it.matches(heapPattern) })
    ?: defaultTestHeap(hostMemoryMb)

// Сборочные единицы исполняемых ролей держат полные контексты приложения и Testcontainers; остальные модули —
// короткие юнит-тесты.
val wideTestModules = setOf(":standalone", ":control-plane", ":worker")

/** Полоса исполнения: при org.gradle.parallel ограничивает число задач тестов, идущих одновременно. */
abstract class TestExecutionLane : BuildService<BuildServiceParameters.None>

// ---------- Порядок классов по измеренной стоимости ----------

/**
 * Стоимость класса: по измерению прошлых прогонов, без истории — по имени (классы на настоящем PostgreSQL
 * в среднем в 20 раз тяжелее остальных). ArchUnit стоит сколь угодно дорого: его классы достаются форкам
 * первыми и импортируют все классы приложения в ещё пустую кучу — после десятка закэшированных контекстов
 * Spring на той же куче он падает по памяти.
 */
fun classCost(className: String, measured: Map<String, Double>): Double = when {
    className.endsWith(".ArchitectureTest") || className.endsWith(".RuntimeArchitectureTest")
            || className.endsWith(".CatalogIntegrationBoundariesTest") -> Double.MAX_VALUE
    else -> measured[className] ?: when {
        "Postgres" in className -> 20.0
        "Integration" in className -> 3.0
        else -> 1.0
    }
}

fun classNameOfClassFile(relativePath: String): String =
    relativePath.removeSuffix(".class").replace('/', '.')

fun readClassCosts(costFile: File): Map<String, Double> {
    if (!costFile.isFile) return emptyMap()
    val properties = Properties()
    costFile.inputStream().use(properties::load)
    return properties.stringPropertyNames().associateWith { properties.getProperty(it).toDoubleOrNull() ?: 0.0 }
}

fun medianOf(values: List<Double>): Double = values.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] }

/**
 * Каталог классов, который обходят в порядке, превращающем раздачу Gradle в расклад по длительности. Gradle
 * раздаёт классы форкам по кругу (MaxNParallelTestClassProcessor: k-й по счёту класс уходит в форк k mod N),
 * не глядя на длительность, поэтому при длинном хвосте (классы на 6–17 минут) одна ветка финиширует рано,
 * а другая тянет прогон. По кругу форк k получает только позиции k, k+N, k+2N…: число классов у форков задано
 * заранее, и одного порядка «дорогие вперёд» мало — при нём два самых тяжёлых класса расходятся по форкам,
 * а третий и четвёртый снова попадают в первые два. Поэтому измеренные классы раскладываются по форкам с учётом
 * вместимости (см. lptOrder), а списки форков чередуются. Порядок выполнения внутри форка — свой у JUnit,
 * на раскладку он не влияет. Меняется только порядок обхода того же дерева: входы задачи и относительные
 * пути классов прежние.
 */
class CostOrderedClassDirs(private val source: FileCollection, private val costFile: Provider<RegularFile>,
                           private val forks: Int) : FileCollection by source {
    override fun getAsFileTree(): FileTree = CostOrderedFileTree(source.asFileTree, costFile, forks)
}

class CostOrderedFileTree(private val source: FileTree, private val costFile: Provider<RegularFile>,
                          private val forks: Int) : FileTree by source {
    override fun visit(visitor: FileVisitor): FileTree {
        val costs = runCatching { readClassCosts(costFile.get().asFile) }.getOrDefault(emptyMap())
        val files = ArrayList<FileVisitDetails>()
        source.visit(object : FileVisitor {
            override fun visitFile(fileDetails: FileVisitDetails) {
                files += fileDetails
            }

            override fun visitDir(dirDetails: FileVisitDetails) = Unit
        })
        val classNames = files.map { classNameOfClassFile(it.relativePath.pathString) }
        val byPriority = files.indices.sortedWith(compareByDescending<Int> { classCost(classNames[it], costs) }
            .thenBy { files[it].relativePath.pathString })
        val classes = byPriority.map {
            TestClassCost(classCost(classNames[it], costs), costs[classNames[it]] ?: 0.0, classNames[it] in costs)
        }
        lptOrder(classes, forks).forEach { visitor.visitFile(files[byPriority[it]]) }
        return this
    }

    // Test обходит candidates как asFileTree().matching(patternSet): обёртка должна пережить matching.
    override fun matching(patterns: PatternFilterable): FileTree =
        CostOrderedFileTree(source.matching(patterns), costFile, forks)

    override fun matching(configureAction: Action<in PatternFilterable>): FileTree =
        CostOrderedFileTree(source.matching(configureAction), costFile, forks)
}

/** Класс в раскладе: priority — место в порядке обхода, time — время, которым класс нагружает форк. */
class TestClassCost(val priority: Double, val time: Double, val measured: Boolean)

/**
 * Порядок обхода для круговой раздачи. classes — в порядке убывания priority. Измеренные классы идут первыми:
 * они несут почти всё время, и каждый из них в прошлый раз дошёл до форка, поэтому позиции в круге у них
 * точные. Остальные идут за ними в прежнем порядке: они лёгкие — иначе были бы измерены, — и расклад
 * измеренных не меняют, даже если Gradle не отправит какой-то из них форку (абстрактный или вспомогательный
 * класс, класс вне фильтра задачи).
 */
fun lptOrder(classes: List<TestClassCost>, forks: Int): List<Int> {
    val indices = classes.indices.toList()
    if (forks <= 1 || classes.size <= forks) return indices
    val known = indices.filter { classes[it].measured }
    val lanes = Array(forks) { ArrayList<Int>() }
    balancedLanes(known.map { classes[it].time }, forks).forEachIndexed { i, fork -> lanes[fork] += known[i] }
    indices.filter { !classes[it].measured }
        .forEachIndexed { i, index -> lanes[(known.size + i) % forks] += index }
    val longest = lanes.maxOf { it.size }
    return buildList {
        for (row in 0 until longest) {
            for (fork in 0 until forks) {
                lanes[fork].getOrNull(row)?.let(::add)
            }
        }
    }
}

/**
 * Расклад по времени с вместимостью, заданной кругом: форк f вмещает ⌈(n − f) / N⌉ классов. Жадный расклад
 * (очередной класс — в наименее загруженный форк со свободным местом) вместимости не видит: класс, намного
 * тяжелее остальных, надолго остаётся максимумом, а классы расходятся по другим форкам, пока там не кончится
 * место. Поэтому затем самый тяжёлый форк обменивается с остальными — тяжёлый класс на лёгкий — пока
 * максимальная загрузка падает больше чем на полсекунды.
 */
fun balancedLanes(times: List<Double>, forks: Int): IntArray {
    val lane = IntArray(times.size)
    val load = DoubleArray(forks)
    // классы форка по возрастанию времени: пара для обмена ищется делением пополам
    val members = Array(forks) { ArrayList<Int>() }
    var last = forks - 1
    fun insert(fork: Int, index: Int) {
        val at = members[fork].binarySearchBy(times[index]) { times[it] }
        members[fork].add(if (at >= 0) at else -(at + 1), index)
    }
    times.indices.forEach { index ->
        var best = -1
        for (step in 1..forks) {
            val fork = (last + step) % forks
            val capacity = (times.size - fork + forks - 1) / forks
            if (members[fork].size < capacity && (best < 0 || load[fork] < load[best])) best = fork
        }
        lane[index] = best
        load[best] += times[index]
        insert(best, index)
        last = best
    }
    while (true) {
        val heaviest = load.indices.maxByOrNull(load::get) ?: break
        var gain = 0.05
        var exchange: Triple<Int, Int, Int>? = null
        for (fork in load.indices.filter { it != heaviest }) {
            val gap = load[heaviest] - load[fork]
            for (heavy in members[heaviest]) {
                // обмен приближает загрузки сильнее всего, когда переводит половину разрыва: ищем класс
                // с временем, ближайшим к (тяжёлый − разрыв / 2), — он или его сосед по возрастанию
                val found = members[fork].binarySearchBy(times[heavy] - gap / 2) { times[it] }
                val at = if (found >= 0) found else -(found + 1)
                for (near in intArrayOf(at - 1, at)) {
                    if (near !in members[fork].indices) continue
                    val light = members[fork][near]
                    val moved = times[heavy] - times[light]
                    val score = minOf(moved, gap - moved)
                    if (score > gain) {
                        gain = score
                        exchange = Triple(fork, heavy, light)
                    }
                }
            }
        }
        val (fork, heavy, light) = exchange ?: break
        members[heaviest].remove(heavy)
        members[fork].remove(light)
        load[heaviest] += times[light] - times[heavy]
        load[fork] += times[heavy] - times[light]
        lane[heavy] = fork
        lane[light] = heaviest
        insert(fork, heavy)
        insert(heaviest, light)
    }
    return lane
}

/** Один класс в прогоне: отпечатки старта и конца суита, мс. */
private data class ClassRun(val className: String, val startMillis: Long, val endMillis: Long)

/**
 * Записывает стоимость каждого класса прогона. Отпечаток старта класса ставится после @BeforeAll, поэтому
 * загрузка контекста Spring и контейнера видна только как промежуток между концом предыдущего класса этого
 * форка и этим отпечатком; стоимость класса — его собственная длительность плюс эта подготовка. Стоимость
 * нужна и тогда, когда тесты упали (а doLast у упавшей задачи не выполняется), поэтому собирается колбэками:
 * суит класса лежит под суитом воркера «Gradle Test Executor N», то есть форк известен точно.
 */
class TestClassCostRecorder(private val costFile: File, private val logger: Logger) : TestListener {
    private val byFork = LinkedHashMap<String, MutableList<ClassRun>>()

    override fun beforeSuite(suite: TestDescriptor) = Unit

    override fun beforeTest(testDescriptor: TestDescriptor) = Unit

    override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) = Unit

    override fun afterSuite(suite: TestDescriptor, result: TestResult) {
        // корень → «Gradle Test Executor N» → суит класса: класс лежит прямо под суитом своего форка
        val fork = suite.parent
        val root = fork?.parent
        if (fork != null && root != null && root.parent == null) {
            byFork.getOrPut(fork.name) { ArrayList() } += ClassRun(suite.name, result.startTime, result.endTime)
        } else if (suite.parent == null) {
            runCatching { record() }.onFailure { logger.info("Test class costs were not recorded: {}", it.message) }
        }
    }

    private fun record() {
        val costs = readClassCosts(costFile).toMutableMap()
        val boots = ArrayList<Double>()
        byFork.values.forEach { lane ->
            lane.sortBy { it.startMillis }
            lane.zipWithNext().forEach { (current, next) ->
                val boot = ((next.startMillis - current.endMillis) / 1000.0).coerceAtLeast(0.0)
                costs[next.className] = (next.endMillis - next.startMillis) / 1000.0 + boot
                boots += boot
            }
        }
        // подготовка первых классов форков неразличима со стартом JVM: им — медиана по прогону
        val firstBoot = medianOf(boots)
        byFork.values.forEach { lane ->
            lane.firstOrNull()?.let { first -> costs[first.className] = (first.endMillis - first.startMillis) / 1000.0 + firstBoot }
        }
        costFile.parentFile.mkdirs()
        costFile.outputStream().use {
            Properties().apply { costs.forEach { (name, cost) -> setProperty(name, cost.toString()) } }
                .store(it, "test class cost, seconds")
        }
    }
}

fun Test.configureBackendTest() {
    useJUnitPlatform()
    // Формула и её обоснование — в defaultTestForks: сьют плоский, кроме длинного хвоста, и почти половина
    // времени форка — ожидание, так что стена обратно пропорциональна числу форков до предела по памяти.
    val wide = project.path in wideTestModules
    maxParallelForks = testForksOverride
        ?: if (wide) defaultTestForks(hostCores, hostMemoryMb, hostAvailableMemoryMb, heapToMb(testHeap)) else 1
    maxHeapSize = testHeap
    val contextMb = if (project.path == ":standalone" && name == "test") 75 else 45
    val contextCache = springContextCacheSize(heapToMb(testHeap), contextMb)
    if (wide) {
        project.logger.lifecycle(
            "Test forks of {}: {} x {} (Spring context cache {}, RAM {} MB, available {} MB, cores {})",
            project.path, maxParallelForks, maxHeapSize, contextCache, hostMemoryMb, hostAvailableMemoryMb, hostCores,
        )
    }
    // Широкие задачи идут по одной: каждая занимает весь бюджет форков. Узким хватает одного форка, двумя
    // задачами сразу они идут параллельно широкой, не откладываясь в хвост прогона.
    usesService(
        project.gradle.sharedServices.registerIfAbsent(
            if (wide) "wideTestLane" else "narrowTestLane",
            TestExecutionLane::class.java,
            Action<BuildServiceSpec<BuildServiceParameters.None>> { maxParallelUsages.set(if (wide) 1 else 2) },
        ),
    )
    // glibc заводит до 8 арен malloc на ядре; на 90 потоках форка это ~0.6G RSS вне учёта JVM.
    environment("MALLOC_ARENA_MAX", "2")
    // Кэш контекстов Spring держит наготове живые контексты (кэши согласования AspectJ,
    // H2, Tomcat). При двух форках на прогон и кэше в 32 каждый форк доходит до предела кучи; OutOfMemoryError
    // в любом тесте тогда обрывает исполнение остальных классов форка («Could not complete execution for
    // Gradle Test Executor N»). Поэтому размер кэша считается от кучи форка. Вытесненный контекст загружается
    // заново (5–7 с), но прогон доходит до конца. См. springContextCacheSize.
    systemProperty("spring.test.context.cache.maxSize", contextCache.toString())
    listOf("hgsdlc.process-supervisor.path", "hgsdlc.test.native-postgres.url",
        "hgsdlc.test.native-postgres.username",
        "hgsdlc.test.s5.volume-root").forEach { key ->
        System.getProperty(key)?.let { systemProperty(key, it) }
    }
    System.getProperty("runtime.snapshot.update")?.let { systemProperty("runtime.snapshot.update", it) }
    // Замер производительности журнала требует Docker и нескольких минут: у него своя задача auditPerformanceTest
    filter.excludeTestsMatching("*.UserActivityJournalPerformanceTest")
    if (wide) {
        // Расклад классов по форкам должен знать число форков: см. CostOrderedClassDirs.
        val costFile = project.layout.buildDirectory.file("test-history/$name.costs")
        testClassesDirs = CostOrderedClassDirs(testClassesDirs, costFile, maxParallelForks)
        addTestListener(TestClassCostRecorder(costFile.get().asFile, logger))
    }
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
    description = "Runs tests in all backend modules (without the suites that need a PostgreSQL container)"
    dependsOn(expectedDirectDependencies.keys.map { "$it:test" })
}

// Нужен Docker. Отдельно от `test`: локальный прогон без демона не должен ни тихо терять эти классы, ни ждать контейнеров.
tasks.register("postgresTest") {
    group = "verification"
    description = "Runs the backend tests that need a PostgreSQL container (Docker)"
    dependsOn(postgresTests.keys.map { "$it:postgresTest" })
}

// Журнал действий на настоящей инфраструктуре (Docker): в общий прогон не входят.
listOf("bootRun", "bootJar", "postgresMigrationTest", "auditKafkaTest", "auditPerformanceTest").forEach { taskName ->
    tasks.register(taskName) {
        dependsOn(":standalone:$taskName")
    }
}
