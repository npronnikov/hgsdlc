package ru.hgd.sdlc.runtime;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.ComponentScans;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.annotation.Schedules;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpClient;
import ru.hgd.sdlc.application.execution.port.out.RunCreationPreparation;
import ru.hgd.sdlc.application.execution.service.OwnedRunRecoveryState;
import ru.hgd.sdlc.application.execution.service.RunCodeViewService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.RuntimeCompositionConfiguration;
import ru.hgd.sdlc.bootstrap.RuntimePersistenceConfiguration;
import ru.hgd.sdlc.bootstrap.RuntimeStartupConfiguration;
import ru.hgd.sdlc.bootstrap.RuntimeSupportConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerApplication;
import ru.hgd.sdlc.bootstrap.api.ApiModuleConfiguration;
import ru.hgd.sdlc.bootstrap.api.ApiOwnerTransportConfiguration;
import ru.hgd.sdlc.bootstrap.scheduling.SchedulerReceiverConfiguration;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobConfiguration;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;
import ru.hgd.sdlc.bootstrap.worker.WorkerHttpConfiguration;
import ru.hgd.sdlc.bootstrap.worker.WorkerModuleConfiguration;

import java.util.Arrays;
import java.util.Set;

class RuntimeArchitectureTest {
    private static final JavaClasses RUNTIME_CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("ru.hgd.sdlc");

    // Only the assistant and execution modules — the two slices whose cycle A13
    // breaks. Kept as a separate class set so the slice rule below is scoped to
    // their relationship and is not tripped by unrelated pre-existing cycles
    // between other application modules.
    private static final JavaClasses ASSISTANT_EXECUTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(
                    "ru.hgd.sdlc.application.assistant",
                    "ru.hgd.sdlc.application.execution");

    @Test
    void retiredExecutionTypesAndFixtureMarkerAreAbsent() {
        Set<String> retired = Set.of(
                "AcpCapacityScheduler",
                "AcpCodingAgentModelCatalogAdapter",
                "AiNodeExecutionService$LegacyTransitions",
                "AiNodeExecutor",
                "ApplicationRoleComponentFilter",
                "BenchmarkDispatcher",
                "BenchmarkEvidenceCleanupService",
                "BenchmarkEvidenceService",
                "BenchmarkJudgeService",
                "BenchmarkLocalEvidenceCleanup",
                "BenchmarkReportController",
                "BenchmarkReportLease",
                "BenchmarkReportService",
                "BenchmarkRunController",
                "CalendarWorkerFixture",
                "CleanupWorkspacesCommand",
                "CommandNodeExecutionService",
                "CommandNodeExecutor",
                "ExecutionApproveUseCase",
                "ExecutionCommandUseCase",
                "ExecutionFindUseCase",
                "ExecutionInputUseCase",
                "ExecutionListUseCase",
                "ExecutionQueryUseCase",
                "ExecutionReworkUseCase",
                "ExecutionStartUseCase",
                "ExecutionSettingsConfiguration",
                "ExternalGateDispatchWorker",
                "ExternalGateNodeExecutor",
                "ExternalGatePollingWorker",
                "ExternalGateResolutionService",
                "ExternalGateTxService",
                "GateDecisionService",
                "GateReviewFinalizationService",
                "GateTransitionService",
                "HistoricalBenchmarkConfiguration",
                "HistoricalRunContinuationConfiguration",
                "HistoricalWorkspacePreparationConfiguration",
                "HumanApprovalNodeExecutor",
                "HumanInputNodeExecutor",
                "JobRegistry$Step",
                "LegacyExternalGateCallbackConfiguration",
                "LegacyExternalGateCallbackResolution",
                "LegacyRunCreationWorkspace",
                "LegacyRunPreparation",
                "LegacyRunPreparationAdapter",
                "LegacyRunStepService",
                "LegacyRunWorkspaceCleanup",
                "LegacyRuntimeController",
                "LegacyRuntimeMonitoring",
                "LocalRunWorkerAdapter",
                "LocalRunWorkspaceCleanup",
                "NodeExecutionRouter",
                "NodeExecutorPort",
                "OwnedGateAdmissionConfiguration",
                "OwnedRunApiConfiguration",
                "PersistenceAdaptersConfig",
                "PluginAdaptersConfig",
                "RevisitOrchestrationService",
                "RunCreator",
                "RunCreatorViews",
                "RunCreationTransactionConfiguration",
                "RunGateOrchestrationService",
                "RunGitRepositoryOperations",
                "RunLifecycleService",
                "RunStartRestartProcess",
                "RunStateTxService",
                "RunWorkspaceCleanupService",
                "RuntimeCommandService",
                "RuntimeQueryService",
                "RuntimeRecoveryInitializer",
                "RuntimeRestMapper",
                "RuntimeSchedulingConfig",
                "ScheduleLeadership",
                "ServerMetricSampleJpaRepository",
                "ServerMetricSampleRepositoryImpl",
                "StandaloneBenchmarkConfiguration",
                "StandaloneV2RunConfiguration",
                "SystemJobs$Cron",
                "SystemJobs$LegacyTimers",
                "TerminalNodeExecutor",
                "WorkerBenchmarkReportConfiguration",
                "WorkerBenchmarkReportReadsConfiguration$NoLegacyTimers",
                "WorkerBenchmarkReportTimer",
                "WorkerExecutionMode",
                "WorkerRegistryRepositoryImpl$RegistryLock",
                "WorkerRegistryRepositoryImpl$ScheduleCandidate",
                "WorkerRuntimeConfiguration",
                "WorkerScheduleDispatchConfiguration",
                "WorkerScheduleLeadership",
                "WorkerScheduleLeadershipConfiguration",
                "WorkspaceService");
        var remaining = RUNTIME_CLASSES.stream().map(JavaClass::getName).filter(name -> {
            String className = name.substring(name.lastIndexOf('.') + 1);
            return retired.stream().anyMatch(type -> className.equals(type) || className.startsWith(type + "$"));
        }).toList();
        assertTrue(remaining.isEmpty(), "Retired execution classes: " + remaining);
        assertNull(RuntimeArchitectureTest.class.getClassLoader().getResource("worker-execution-test-fixtures"));
    }

    @Test
    void applicationComponentsAreRegisteredExplicitly() {
        var scanned = RUNTIME_CLASSES.stream()
                .filter(type -> type.isAnnotatedWith(ComponentScan.class) || type.isMetaAnnotatedWith(ComponentScan.class)
                        || type.isAnnotatedWith(ComponentScans.class) || type.isMetaAnnotatedWith(ComponentScans.class))
                .map(JavaClass::getName).toList();
        assertTrue(scanned.isEmpty(), "Component scanning in application configuration: " + scanned);
        noClasses().should().dependOnClassesThat().haveFullyQualifiedName(
                        "org.springframework.context.annotation.ClassPathBeanDefinitionScanner")
                .orShould().dependOnClassesThat().haveFullyQualifiedName(
                        "org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider")
                .check(RUNTIME_CLASSES);
    }

    @Test
    void roleRootsReuseTheSharedAndRoleSpecificConfigurations() {
        var api = Set.of(ApiApplication.class.getAnnotation(Import.class).value());
        var worker = Set.of(WorkerApplication.class.getAnnotation(Import.class).value());
        var standalone = Set.of(HgdSdlcApplication.class.getAnnotation(Import.class).value());
        var shared = Set.of(RuntimeCompositionConfiguration.class, RuntimeStartupConfiguration.class);
        assertTrue(api.containsAll(shared));
        assertTrue(worker.containsAll(shared));
        assertTrue(standalone.containsAll(shared));
        assertTrue(api.containsAll(Set.of(ApiModuleConfiguration.class, ApiOwnerTransportConfiguration.class)));
        assertFalse(api.contains(WorkerModuleConfiguration.class));
        assertFalse(api.contains(WorkerHttpConfiguration.class));
        assertTrue(worker.containsAll(Set.of(WorkerModuleConfiguration.class, WorkerHttpConfiguration.class)));
        assertFalse(worker.contains(ApiModuleConfiguration.class));
        assertFalse(worker.contains(ApiOwnerTransportConfiguration.class));
        assertTrue(standalone.containsAll(Set.of(ApiModuleConfiguration.class, WorkerModuleConfiguration.class)));
        assertFalse(standalone.contains(ApiOwnerTransportConfiguration.class));
        assertFalse(standalone.contains(WorkerHttpConfiguration.class));

        var composition = Set.of(RuntimeCompositionConfiguration.class.getAnnotation(Import.class).value());
        assertTrue(composition.containsAll(Set.of(RuntimePersistenceConfiguration.class, RuntimeSupportConfiguration.class,
                SystemJobConfiguration.class, SchedulerReceiverConfiguration.class)));
        assertFalse(composition.contains(RuntimeStartupConfiguration.class));
    }

    @Test
    void legacyTimerRegistrationsAreAbsentFromSystemJobs() {
        Set<String> retired = Set.of("ASSISTANT_CHAT_EXPIRY", "RUN_SCHEDULE_DISPATCH", "PR_QUEUE",
                "CATALOG_PR_QUEUE", "BENCHMARK_DISPATCH", "BENCHMARK_EVIDENCE", "BENCHMARK_JUDGE",
                "WORKER_METRIC_PRUNE", "IDEMPOTENCY_PRUNE", "SCHEDULER_HISTORY_PRUNE",
                "SYSTEM_DATA_PRUNE", "WORKER_EXTERNAL_GATE_POLL");
        var remaining = Arrays.stream(SystemJobs.class.getDeclaredFields())
                .map(java.lang.reflect.Field::getName).filter(retired::contains).toList();
        assertTrue(remaining.isEmpty(), "Retired timer registrations: " + remaining);
    }

    @Test
    void systemJobsUseProgrammaticRegistrations() {
        assertFalse(RUNTIME_CLASSES.stream()
                .flatMap(type -> type.getMethods().stream())
                .anyMatch(method -> method.isAnnotatedWith(Scheduled.class) || method.isAnnotatedWith(Schedules.class)));
    }

    @Test
    void architectureScanIncludesAllBackendModules() {
        assertTrue(RUNTIME_CLASSES.contain(RunEntity.class));
        assertTrue(RUNTIME_CLASSES.contain(WorkerHttpClient.class));
        assertTrue(RUNTIME_CLASSES.contain(RunCodeViewService.class));
        assertTrue(ASSISTANT_EXECUTION.contain(RunCodeViewService.class));
    }

    @Test
    void apiDependsOnlyOnRuntimeCommandAndQueryServices() {
        DescribedPredicate<JavaClass> allowedDependencies = new DescribedPredicate<>("allowed runtime api dependencies") {
            @Override
            public boolean test(JavaClass input) {
                if (input == null) {
                    return true;
                }
                String packageName = input.getPackageName();
                String simpleName = input.getSimpleName();

                if (packageName.startsWith("java.")
                        || packageName.startsWith("javax.")
                        || packageName.startsWith("jakarta.")
                        || packageName.startsWith("org.springframework.")
                        || packageName.startsWith("com.fasterxml.")
                        || "lombok".equals(packageName)) {
                    return true;
                }
                if (packageName.startsWith("ru.hgd.sdlc.adapters.rest.runtime")) {
                    return true;
                }
                if (packageName.startsWith("ru.hgd.sdlc.adapters.rest.idempotency")) {
                    return true;
                }
                if (packageName.startsWith("ru.hgd.sdlc.domain.execution")) {
                    return true;
                }
                if (input.getName().equals("ru.hgd.sdlc.application.scheduling.SchedulerDiagnosticsQuery")) {
                    return true;
                }
                if (packageName.startsWith("ru.hgd.sdlc.application.execution")
                        && ("RunCancellationViews".equals(simpleName)
                        || "RunModelPreflightUseCase".equals(simpleName)
                        || "RunContinuationUseCase".equals(simpleName)
                        || "RuntimeMonitoringQuery".equals(simpleName)
                        || "RunPurgeUseCase".equals(simpleName)
                        || input.getName().startsWith("ru.hgd.sdlc.application.execution.port.in.RuntimeMonitoringQuery$")
                        || "RuntimeReadViews".equals(simpleName)
                        || "RunFailureSnapshotAvailability".equals(simpleName)
                        || "RunFailureSnapshotUseCase".equals(simpleName)
                        || "RunWorkspaceQueryUseCase".equals(simpleName)
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.RunOwnerDataQueryUseCase")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.RunFileEditUseCase")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.GateCommandUseCase")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.GateCommandStatusUseCase")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.GateReadViews")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.GateAssistantMutationAccess")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.GateChatHistory")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.GateConversationActions")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.TakeoverActions")
                        || "ExecutionGateReviewUseCase".equals(simpleName)
                        || "ExecutionClarificationUseCase".equals(simpleName)
                        || input.getName().startsWith("ru.hgd.sdlc.application.execution.port.in.ExecutionClarificationUseCase$")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.DebugContinuationPublicCommands")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.DebugContinuationOptions")
                        || "RunMcpPreflightUseCase".equals(simpleName)
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.RunCreationViews")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.WorkerOperatorDrainUseCase")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.WorkerOperatorRecoveryUseCase"))) {
                    return true;
                }
                if (packageName.startsWith("ru.hgd.sdlc.application.execution.result")) {
                    return true;
                }
                if (packageName.startsWith("ru.hgd.sdlc.application.execution.command")) {
                    return true;
                }
                if (input.getName().equals("ru.hgd.sdlc.application.execution.support.RunUserFileManifest")) {
                    return true;
                }
                if (packageName.startsWith("ru.hgd.sdlc.application.execution.service")) {
                    return "RunScheduleViews".equals(simpleName);
                }
                if (packageName.startsWith("ru.hgd.sdlc.application.serverstate.service")) {
                    return "ServerMetricQueryService".equals(simpleName)
                            || "WorkerLiveObservability".equals(simpleName);
                }
                if (packageName.startsWith("ru.hgd.sdlc.domain.serverstate")) {
                    return true;
                }
                if (input.getName().equals("ru.hgd.sdlc.application.project.port.in.ProjectAccess")) {
                    return true; // Owner guard for Run creation and schedule adapters.
                }
                if (input.getName().equals("ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries")) {
                    return true; // Read current identity for command authorization and replay.
                }
                if (packageName.startsWith("ru.hgd.sdlc.domain.auth")
                        || packageName.startsWith("ru.hgd.sdlc.domain.shared")
                        || packageName.startsWith("ru.hgd.sdlc.application.authz")
                        || packageName.startsWith("ru.hgd.sdlc.application.idempotency")) {
                    return true;
                }
                return false;
            }
        };

        classes()
                .that()
                .resideInAPackage("..adapters.rest.runtime..")
                .should()
                .onlyDependOnClassesThat(allowedDependencies)
                .check(RUNTIME_CLASSES);
    }

    @Test
    void workerHttpClientsDoNotDependOnInternalControllers() {
        noClasses()
                .that().resideInAPackage("..adapters.internal.worker..")
                .and().haveSimpleNameEndingWith("Client")
                .should().dependOnClassesThat()
                .haveNameMatching("ru\\.hgd\\.sdlc\\.adapters\\.internal\\.worker\\..*Controller(\\$.*)?")
                .check(RUNTIME_CLASSES);
    }

    @Test
    void runtimeQueriesDoNotDependOnLocalRunCodeImplementation() {
        noClasses()
                .that().haveSimpleName("RunReadQueryService").or().haveSimpleName("RunWorkspaceQueryService")
                .should().dependOnClassesThat().haveSimpleName("RunCodeViewService")
                .check(RUNTIME_CLASSES);
    }

    @Test
    void workspacePathResolutionDoesNotDependOnRunStepService() {
        noClasses()
                .that().haveSimpleName("RunWorkspacePaths")
                .or().haveSimpleName("ProjectWorkspacePathResolver")
                .should().dependOnClassesThat()
                .haveNameMatching("ru\\.hgd\\.sdlc\\.application\\.execution\\.service\\.(?:Legacy)?RunStepService(\\$.*)?")
                .check(RUNTIME_CLASSES);
    }

    @Test
    void ownedGateAdmissionDoesNotDependOnBenchmarkCases() {
        noClasses()
                .that().haveSimpleName("OwnedGateAdmission")
                .should().dependOnClassesThat().resideInAPackage("..application.benchmark..")
                .check(RUNTIME_CLASSES);
    }

    // --- Review A13: break the application.assistant <-> application.execution cycle ---

    @Test
    void executionSliceMustNotDependOnAssistantModule() {
        // Execution must not reach into the assistant module at all. Gate-chat
        // persistence flows through execution.port.out.GateChatStore (A13), and
        // run-skill materialization flows through execution.port.out.
        // RunSkillMaterializerPort implemented by an assistant-side adapter (WB) —
        // so no application.execution class imports application.assistant.* or
        // domain.assistant.*. Expanded from the former port.out+domain scope to the
        // whole assistant module so any new execution->assistant edge fails fast.
        noClasses()
                .that()
                .resideInAPackage("..application.execution..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "..application.assistant..",
                        "..domain.assistant..")
                .check(RUNTIME_CLASSES);
    }

    @Test
    void assistantAndExecutionSlicesMustNotFormACycle() {
        // Module-acyclicity guard (SlicesRuleDefinition) for the assistant<->
        // execution cycle. Scoped to the two modules so unrelated pre-existing
        // cycles elsewhere (execution<->authz, catalog<->publication, ...) do not
        // trip it. assistant -> execution is the single legitimate direction
        // (RunContextFetcher reads runtime query/node-execution data). The former
        // execution -> assistant back-edges are gone: gate chat via the
        // execution-owned GateChatStore (A13), and run-skill materialization via
        // the execution-owned RunSkillMaterializerPort (WB) — so the slices are
        // acyclic with no ignoreDependency grandfather clause.
        SlicesRuleDefinition.slices()
                .matching("ru.hgd.sdlc.application.(*)..")
                .namingSlices("application[$1]")
                .should().beFreeOfCycles()
                .check(ASSISTANT_EXECUTION);
    }

    @Test
    void runtimeControllerMustNotDependOnAcpAdapterImplementations() {
        noClasses()
                .that()
                .haveSimpleName("RuntimeController")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("..adapters.plugin.agent.acp..")
                .check(RUNTIME_CLASSES);
    }

    @Test
    void querySideMustNotDependOnCommandPackage() {
        noClasses()
                .that()
                .haveSimpleName("RunReadQueryService")
                .or()
                .haveSimpleName("RunWorkspaceQueryService")
                .or()
                .haveSimpleName("GitReviewService")
                .or()
                .haveSimpleName("NodeLogService")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("..application.execution.command..")
                .check(RUNTIME_CLASSES);
    }

    @Test
    void runCreationPreparationIsIndependentOfExecutionLifecycle() {
        noClasses()
                .should()
                .haveSimpleName("RunLifecycleService")
                .check(RUNTIME_CLASSES);

        noClasses()
                .that()
                .implement(RunCreationPreparation.class)
                .should()
                .dependOnClassesThat()
                .haveSimpleName("RunLifecycleService")
                .orShould()
                .dependOnClassesThat()
                .haveSimpleName("RunStateTxService")
                .check(RUNTIME_CLASSES);
    }

    @Test
    void ownedRunRecoveryIsIndependentOfCombinedRuntimeState() {
        noClasses()
                .that()
                .implement(OwnedRunRecoveryState.class)
                .should()
                .dependOnClassesThat()
                .haveSimpleName("RunStateTxService")
                .check(RUNTIME_CLASSES);
    }

    @Test
    void commandSideMustNotDependOnQuerySideServices() {
        noClasses()
                .that()
                .haveSimpleName("RunStepService")
                .should()
                .dependOnClassesThat()
                .haveSimpleName("RunReadQueryService")
                .orShould()
                .dependOnClassesThat()
                .haveSimpleName("RunWorkspaceQueryService")
                .orShould()
                .dependOnClassesThat()
                .haveSimpleName("GitReviewService")
                .orShould()
                .dependOnClassesThat()
                .haveSimpleName("NodeLogService")
                .check(RUNTIME_CLASSES);
    }

    @Test
    void ownedNodeExecutionServicesDoNotDependOnTheCoordinator() {
        noClasses()
                .that().haveNameMatching("ru\\.hgd\\.sdlc\\.application\\.(execution|externalgate)\\.service\\."
                        + "(AiNodeExecutionService|OwnedStepTransitions|OwnedCommandNodeExecutionService"
                        + "|OwnedHumanGateOpening|OwnedGateInputApplier|OwnedGateApprovalApplier|RunTerminalService"
                        + "|ExternalGateRunPreparation|ExternalGateOpenTxService)(\\$.*)?")
                .should().dependOnClassesThat()
                .haveNameMatching("ru\\.hgd\\.sdlc\\.application\\.execution\\.service\\.RunStepService(\\$.*)?")
                .check(RUNTIME_CLASSES);
    }

    @Test
    void commonStepTransitionsDoNotDependOnSpecificNodeExecutors() {
        noClasses()
                .that().haveNameMatching("ru\\.hgd\\.sdlc\\.application\\.execution\\.service\\.OwnedStepTransitions(\\$.*)?")
                .should().dependOnClassesThat()
                .haveNameMatching("ru\\.hgd\\.sdlc\\.application\\.(execution|externalgate)\\.service\\."
                        + "(AiNodeExecutionService|OwnedAcpAttemptStart|OwnedAcpClarification|OwnedCommandNodeExecutionService"
                        + "|OwnedHumanGateOpening|OwnedGateInputApplier|OwnedGateApprovalApplier|RunTerminalService"
                        + "|ExternalGateRunPreparation|ExternalGateOpenTxService)(\\$.*)?")
                .check(RUNTIME_CLASSES);
    }

    @Test
    void applicationServicesMustNotUseDirectCliOrFsApis() {
        noClasses()
                .that()
                .resideInAPackage("..application.execution.service..")
                .should()
                .dependOnClassesThat()
                .haveFullyQualifiedName("java.nio.file.Files")
                .check(RUNTIME_CLASSES);

        noClasses()
                .that()
                .resideInAPackage("..application.execution.service..")
                .should()
                .dependOnClassesThat()
                .haveFullyQualifiedName("java.lang.ProcessBuilder")
                .check(RUNTIME_CLASSES);

        noClasses()
                .that()
                .resideInAPackage("..application.execution.service..")
                .should()
                .dependOnClassesThat()
                .haveFullyQualifiedName("java.io.RandomAccessFile")
                .check(RUNTIME_CLASSES);
    }

    @Test
    void applicationSharedLayerMustNotUseProcessBuilder() {
        noClasses()
                .that()
                .resideInAPackage("ru.hgd.sdlc.application.shared..")
                .should()
                .dependOnClassesThat()
                .haveFullyQualifiedName("java.lang.ProcessBuilder")
                .check(RUNTIME_CLASSES);
    }

    @Test
    void writeSideServicesDependOnSplitTxServices() {
        classes()
                .that()
                .haveSimpleName("RunStepService")
                .should()
                .dependOnClassesThat()
                .haveSimpleName("OwnedStepTransitions")
                .check(RUNTIME_CLASSES);

        classes()
                .that().haveSimpleName("OwnedStepTransitions")
                .should().dependOnClassesThat().haveSimpleName("RunNodeTransitionTxService")
                .check(RUNTIME_CLASSES);

        classes()
                .that().haveNameMatching("ru\\.hgd\\.sdlc\\.application\\.(execution|externalgate)\\.service\\."
                        + "(AiNodeExecutionService|OwnedCommandNodeExecutionService|OwnedHumanGateOpening"
                        + "|ExternalGateRunPreparation|RunTerminalService)")
                .should().dependOnClassesThat().haveSimpleName("NodeExecutionTxService")
                .check(RUNTIME_CLASSES);
    }
}
