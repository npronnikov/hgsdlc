package ru.hgd.sdlc.runtime;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.annotation.Schedules;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpClient;
import ru.hgd.sdlc.application.execution.port.out.RunCreationPreparation;
import ru.hgd.sdlc.application.execution.service.OwnedRunRecoveryState;
import ru.hgd.sdlc.application.execution.service.RunCodeViewService;
import ru.hgd.sdlc.domain.execution.RunEntity;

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
                        && ("ExecutionCommandUseCase".equals(simpleName)
                        || "ExecutionCancelUseCase".equals(simpleName)
                        || "RunModelPreflightUseCase".equals(simpleName)
                        || "RunContinuationUseCase".equals(simpleName)
                        || "ExecutionQueryUseCase".equals(simpleName)
                        || "RuntimeMonitoringQuery".equals(simpleName)
                        || "RunPurgeUseCase".equals(simpleName)
                        || input.getName().startsWith("ru.hgd.sdlc.application.execution.port.in.RuntimeMonitoringQuery$")
                        || "ExecutionRunReadUseCase".equals(simpleName)
                        || "RunFailureSnapshotAvailability".equals(simpleName)
                        || "RunFailureSnapshotUseCase".equals(simpleName)
                        || "RunWorkspaceQueryUseCase".equals(simpleName)
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.RunOwnerDataQueryUseCase")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.RunFileEditUseCase")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.GateCommandUseCase")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.GateCommandStatusUseCase")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.GateReadUseCase")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.GateAssistantMutationAccess")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.GateChatHistory")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.GateConversationActions")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.TakeoverActions")
                        || "ExecutionGateReviewUseCase".equals(simpleName)
                        || "ExecutionClarificationUseCase".equals(simpleName)
                        || input.getName().startsWith("ru.hgd.sdlc.application.execution.port.in.ExecutionClarificationUseCase$")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.DebugContinuationCommands")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.DebugContinuationOptions")
                        || "RunMcpPreflightUseCase".equals(simpleName)
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.RunCreationUseCase")
                        || input.getName().equals("ru.hgd.sdlc.application.execution.port.in.RunCreator")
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
                    return "RuntimeCommandService".equals(simpleName)
                            || "RuntimeQueryService".equals(simpleName)
                            || "RunScheduleService".equals(simpleName);
                }
                if (packageName.startsWith("ru.hgd.sdlc.application.serverstate.service")) {
                    return "ServerMetricQueryService".equals(simpleName)
                            || "WorkerLiveObservability".equals(simpleName);
                }
                if (packageName.startsWith("ru.hgd.sdlc.domain.serverstate")) {
                    return true;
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
                .that().haveSimpleName("RuntimeQueryService").or().haveSimpleName("RunWorkspaceQueryService")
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
                .or().haveSimpleName("LegacyRuntimeController")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("..adapters.plugin.agent.acp..")
                .check(RUNTIME_CLASSES);
    }

    @Test
    void querySideMustNotDependOnCommandPackage() {
        noClasses()
                .that()
                .haveSimpleName("RuntimeQueryService")
                .or().haveSimpleName("RunReadQueryService")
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
                .haveSimpleName("RuntimeCommandService")
                .or()
                .haveSimpleName("RunLifecycleService")
                .or()
                .haveSimpleName("LegacyRunStepService")
                .or()
                .haveSimpleName("RunStepService")
                .or()
                .haveSimpleName("GateDecisionService")
                .should()
                .dependOnClassesThat()
                .haveSimpleName("RuntimeQueryService")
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
                .haveSimpleName("RunLifecycleService")
                .or()
                .haveSimpleName("LegacyRunStepService")
                .or()
                .haveSimpleName("RunStepService")
                .or()
                .haveSimpleName("GateDecisionService")
                .should()
                .dependOnClassesThat()
                .haveSimpleName("RunStateTxService")
                .orShould()
                .dependOnClassesThat()
                .haveSimpleName("NodeExecutionTxService")
                .orShould()
                .dependOnClassesThat()
                .haveSimpleName("GateTxService")
                .orShould()
                .dependOnClassesThat()
                .haveSimpleName("PublishPipelineTxService")
                .orShould()
                .dependOnClassesThat()
                .haveSimpleName("AuditTxService")
                .check(RUNTIME_CLASSES);
    }
}
