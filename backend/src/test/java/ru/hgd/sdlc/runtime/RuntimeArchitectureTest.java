package ru.hgd.sdlc.runtime;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

class RuntimeArchitectureTest {
    private static final JavaClasses RUNTIME_CLASSES = new ClassFileImporter()
            .importPackages("ru.hgd.sdlc");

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
                        || packageName.startsWith("com.fasterxml.")) {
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
                if (packageName.startsWith("ru.hgd.sdlc.application.execution")
                        && ("ExecutionCommandUseCase".equals(simpleName)
                        || "ExecutionQueryUseCase".equals(simpleName))) {
                    return true;
                }
                if (packageName.startsWith("ru.hgd.sdlc.application.execution.result")) {
                    return true;
                }
                if (packageName.startsWith("ru.hgd.sdlc.application.execution.command")) {
                    return true;
                }
                if (packageName.startsWith("ru.hgd.sdlc.application.execution.service")) {
                    return "RuntimeCommandService".equals(simpleName)
                            || "RuntimeQueryService".equals(simpleName)
                            || "RunScheduleService".equals(simpleName);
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
                .haveSimpleName("RuntimeQueryService")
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
    void commandSideMustNotDependOnQuerySideServices() {
        noClasses()
                .that()
                .haveSimpleName("RuntimeCommandService")
                .or()
                .haveSimpleName("RunLifecycleService")
                .or()
                .haveSimpleName("RunStepService")
                .or()
                .haveSimpleName("GateDecisionService")
                .should()
                .dependOnClassesThat()
                .haveSimpleName("RuntimeQueryService")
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
