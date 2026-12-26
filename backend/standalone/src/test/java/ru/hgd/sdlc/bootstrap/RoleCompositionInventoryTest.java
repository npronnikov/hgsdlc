package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.ResolvableType;
import org.springframework.data.repository.core.support.RepositoryFactoryInformation;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.config.TaskManagementConfigUtils;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.util.ClassUtils;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.internal.scheduler.HttpSchedulerWorkerDelivery;
import ru.hgd.sdlc.adapters.internal.worker.WorkerAssistantConversationClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerDebugContinuationClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerFailureSnapshotClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateConversationClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerModelCatalogClient;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.assistant.port.out.AssistantEventPublisher;
import ru.hgd.sdlc.application.execution.port.in.DebugContinuationPublicCommands;
import ru.hgd.sdlc.application.execution.port.in.GateConversationActions;
import ru.hgd.sdlc.application.execution.port.in.RunContinuationUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunFailureSnapshotAvailability;
import ru.hgd.sdlc.application.execution.port.in.RunFailureSnapshotUseCase;
import ru.hgd.sdlc.application.execution.port.in.TakeoverActions;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.AiNodeExecutionSettings;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunGitIdentitySettings;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerLifecycle;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogRefresh;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.RunEventPublisher;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.execution.service.DebugContinuationService;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotService;
import ru.hgd.sdlc.application.execution.service.RoutedDebugContinuation;
import ru.hgd.sdlc.application.execution.service.RoutedFailureSnapshots;
import ru.hgd.sdlc.application.execution.service.RoutedRunContinuation;
import ru.hgd.sdlc.application.execution.service.RoutedRunFailureSnapshotAvailability;
import ru.hgd.sdlc.application.execution.service.RoutedTakeover;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.RunWorkerWakeRouter;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.scheduling.JournaledScheduledRunWake;
import ru.hgd.sdlc.application.scheduling.LocalSchedulerWorkerDelivery;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.ScheduledRunWake;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerRunWakeDelivery;
import ru.hgd.sdlc.application.scheduling.SchedulerWorkerDelivery;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;
import ru.hgd.sdlc.application.settings.ExecutionSettingsSnapshotReader;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.scheduler.SchedulerEngine;
import ru.hgd.sdlc.testing.postgres.TestPostgres;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** Opt-in inventory for comparing actual composition across architecture changes. */
@Testcontainers(disabledWithoutDocker = true)
@EnabledIfEnvironmentVariable(named = "HGSDLC_CAPTURE_ROLE_INVENTORY", matches = "true")
class RoleCompositionInventoryTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = TestPostgres.migratedDatabase();

    @TempDir
    Path temp;

    @Test
    void captureAllRoleCompositions() throws Exception {
        WorkerSchemaTestDatabase.migrate(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        for (boolean scheduler : List.of(false, true)) {
            capture(HgdSdlcApplication.class, ApplicationRole.STANDALONE, false, scheduler);
            capture(HgdSdlcApplication.class, ApplicationRole.STANDALONE, true, scheduler);
            capture(ApiApplication.class, ApplicationRole.API, true, scheduler);
            capture(WorkerApplication.class, ApplicationRole.WORKER, true, scheduler);
        }
    }

    private void capture(Class<?> root, ApplicationRole role, boolean postgres, boolean scheduler) throws Exception {
        String label = role.name().toLowerCase(Locale.ROOT) + "-" + (postgres ? "postgres" : "h2")
                + "-scheduler-" + scheduler;
        Path workspace = Files.createDirectory(temp.resolve(label));
        UUID volume = UUID.randomUUID();
        Files.writeString(workspace.resolve(".hgsdlc-volume-id"), volume.toString());
        String database = postgres ? DATABASE.getJdbcUrl() :
                "jdbc:h2:mem:" + label + ";MODE=PostgreSQL";
        var application = RoleApplication.builder(root, role).profiles("local");
        if (role == ApplicationRole.WORKER) {
            application.initializers(StandaloneTestEnvironment::configureWorkerProfile);
            // Split Worker on macOS cannot instantiate the Linux supervisor. All other beans remain real.
            application.initializers(context -> context.addBeanFactoryPostProcessor(factory -> {
                var definition = (AbstractBeanDefinition) factory.getBeanDefinition("workerProcessResources");
                definition.setInstanceSupplier(() -> processFixture(workspace, volume, label));
            }));
        }
        var arguments = List.of(
                "--server.address=127.0.0.1", "--server.port=0", "--spring.jmx.enabled=false",
                "--logging.file.name=", "--logging.level.root=WARN", "--catalog.seed.repo-url=",
                "--runtime.external-gate.secret-store-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "--spring.datasource.url=" + database,
                "--spring.datasource.username=" + (postgres ? DATABASE.getUsername() : "sa"),
                "--spring.datasource.password=" + (postgres ? DATABASE.getPassword() : ""),
                "--hgsdlc.application.role=" + role.name().toLowerCase(Locale.ROOT),
                "--hgsdlc.scheduler.enabled=" + scheduler,
                "--hgsdlc.worker.id=" + label,
                "--hgsdlc.worker.endpoint=http://127.0.0.1:8080",
                "--hgsdlc.worker.workspace-root=" + workspace,
                "--hgsdlc.worker.workspace-volume-id=" + volume,
                "--spring.liquibase.enabled=" + (role != ApplicationRole.WORKER));
        var context = application.run(arguments.toArray(String[]::new));
        var resources = context.getBeanProvider(WorkerProcessConfiguration.WorkerProcessResources.class).getIfAvailable();
        try (context) {
            assertThat(context.getBeansOfType(RuntimeStartupAdmission.class)).hasSize(1);
            assertThat(context.getBeansOfType(ProjectAccess.class)).containsOnlyKeys("projectAuthorization");
            assertThat(context.getBean(RuntimeStartupAdmission.class).isReady()).isTrue();
            assertThat(context.getBeanNamesForType(ResolvableType.forClassWithGenerics(
                    ApplicationListener.class, ApplicationReadyEvent.class))).containsExactly("runtimeLaunchAdmission");
            var admissionDefinition = context.getBeanFactory().getBeanDefinition("runtimeLaunchAdmission");
            assertThat(context.getType(admissionDefinition.getFactoryBeanName())).isEqualTo(RuntimeStartupConfiguration.class);
            assertThat(context.getBeansOfType(DataSource.class)).containsOnlyKeys("dataSource");
            assertThat(context.getBeansOfType(EntityManagerFactory.class)).containsOnlyKeys("entityManagerFactory");
            // журнал действий — вне persistence unit платформы: свои строки он читает и пишет через JDBC (AuditStore)
            assertThat(context.getBean(EntityManagerFactory.class).getMetamodel().getEntities()).hasSize(51);
            assertThat(context.getBeansOfType(PlatformTransactionManager.class)).containsOnlyKeys("transactionManager");
            assertThat(context.getBeansOfType(RepositoryFactoryInformation.class).values()).hasSize(50)
                    .extracting(factory -> factory.getRepositoryInformation().getRepositoryInterface())
                    .doesNotHaveDuplicates();
            assertThat(context.getBeansOfType(FailureSnapshotRepository.class)).containsOnlyKeys("failureSnapshotRepository");
            assertThat(context.getBeansOfType(JobRegistry.class)).hasSize(1);
            String annotationProcessor = TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME;
            assertThat(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class)).containsOnlyKeys(annotationProcessor);
            var scheduledTasks = context.getBeansOfType(ScheduledTaskHolder.class);
            assertThat(scheduledTasks.get(annotationProcessor).getScheduledTasks()).isEmpty();
            if (role == ApplicationRole.API) {
                assertThat(scheduledTasks).containsOnlyKeys(annotationProcessor);
            } else {
                assertThat(scheduledTasks).containsOnlyKeys(annotationProcessor, "ownedWorkerTimers");
                assertThat(scheduledTasks.get("ownedWorkerTimers").getScheduledTasks()).hasSize(2);
            }
            assertThat(context.getBeansOfType(RunEventPublisher.class)).hasSize(1);
            assertThat(context.getBeansOfType(AssistantEventPublisher.class)).hasSize(1);
            assertThat(context.getBeansOfType(WorkerRegistrationSession.class)).hasSize(role == ApplicationRole.API ? 0 : 1);
            assertThat(context.getBeansOfType(WorkerRuntimeLifecycle.class)).hasSize(role == ApplicationRole.API ? 0 : 1);
            assertSchedulerBindings(role, scheduler, context);
            assertOwnerBindings(role, context);
            inventory(label, context);
        } finally {
            if (resources != null) {
                resources.lease().close();
            }
        }
    }

    private static void assertSchedulerBindings(ApplicationRole role, boolean scheduler, ConfigurableApplicationContext context) {
        boolean globalScheduler = scheduler && role != ApplicationRole.WORKER;
        boolean workerReceiver = scheduler && role != ApplicationRole.API;
        assertThat(context.getBeansOfType(SchedulerEngine.class)).hasSize(globalScheduler ? 1 : 0);
        assertThat(context.getBeansOfType(RunScheduleDispatchJob.class)).hasSize(globalScheduler ? 1 : 0);
        assertThat(context.getBeansOfType(SchedulerWorkerDelivery.class)).hasSize(globalScheduler ? 1 : 0);
        assertThat(context.getBeansOfType(SchedulerRunWakeDelivery.class)).hasSize(globalScheduler ? 1 : 0);
        assertThat(context.getBeansOfType(ScheduledRunWake.class)).hasSize(globalScheduler ? 1 : 0);
        if (globalScheduler) {
            var delivery = context.getBean(SchedulerWorkerDelivery.class);
            assertThat(delivery).isSameAs(context.getBean(SchedulerRunWakeDelivery.class))
                    .isInstanceOf(role == ApplicationRole.API ? HttpSchedulerWorkerDelivery.class : LocalSchedulerWorkerDelivery.class);
            assertThat(context.getBean(ScheduledRunWake.class)).isInstanceOf(JournaledScheduledRunWake.class);
        }
        assertThat(context.getBeansOfType(WorkerSchedulerReceiver.class)).hasSize(workerReceiver ? 1 : 0);
        assertThat(context.getBeansOfType(SchedulerInvocationJournal.class)).hasSize(scheduler ? 1 : 0);
        assertThat(context.getBeansOfType(SchedulerInvocationExecutor.class)).hasSize(scheduler ? 1 : 0);
        assertThat(context.containsBean("schedulerWorkerRoutes")).isEqualTo(scheduler && role == ApplicationRole.WORKER);
        assertThat(context.containsBean("schedulerPrivateSecurity")).isEqualTo(scheduler && role == ApplicationRole.WORKER);

        var jobs = EnumSet.noneOf(SchedulerJobName.class);
        if (globalScheduler) {
            jobs.addAll(EnumSet.of(SchedulerJobName.RUN_SCHEDULE_DISPATCH, SchedulerJobName.CATALOG_PR_QUEUE,
                    SchedulerJobName.ASSISTANT_CHAT_EXPIRY, SchedulerJobName.SYSTEM_DATA_PRUNE,
                    SchedulerJobName.BENCHMARK_REPORT, SchedulerJobName.NOTIFICATION_DELIVERY,
                    SchedulerJobName.SCHEDULER_WORKER_SYNC, SchedulerJobName.RUN_RETENTION_PURGE));
        }
        if (workerReceiver) {
            jobs.addAll(EnumSet.of(SchedulerJobName.PR_QUEUE, SchedulerJobName.BENCHMARK_DISPATCH,
                    SchedulerJobName.BENCHMARK_EVIDENCE, SchedulerJobName.BENCHMARK_JUDGE,
                    SchedulerJobName.WORKER_EXTERNAL_GATE_POLL));
        }
        assertThat(context.getBeansOfType(ScheduledJobHandler.class).values())
                .extracting(ScheduledJobHandler::job).containsExactlyInAnyOrderElementsOf(jobs);
        var localJobs = assertThat(context.getBean(JobRegistry.class).registrations())
                .extracting(registration -> registration.job().name());
        if (role == ApplicationRole.API) {
            localJobs.isEmpty();
        } else {
            localJobs.containsExactlyInAnyOrder("workspace-cleanup-queue", "server-metric-sample", "worker-heartbeat",
                    "worker-run-queue", "acp-deferred-cleanup", "mcp-diagnostic-cleanup");
        }
    }

    private static void assertOwnerBindings(ApplicationRole role, ConfigurableApplicationContext context) {
        assertThat(context.getBeansOfType(CodingAgentModelCatalogPort.class)).containsOnlyKeys("sharedWorkerModelCatalog");
        assertThat(context.getBeansOfType(RunGitIdentitySettings.class)).containsOnlyKeys("runGitIdentitySettings");
        int physicalBindings = role == ApplicationRole.API ? 0 : 1;
        assertThat(context.getBeansOfType(AcpProcessSettings.class)).hasSize(physicalBindings);
        assertThat(context.getBeansOfType(AiNodeExecutionSettings.class)).hasSize(physicalBindings);
        assertThat(context.getBeansOfType(WorkspaceRootProvider.class)).hasSize(physicalBindings);
        assertThat(context.getBeansOfType(ExecutionSettingsSnapshotReader.class)).hasSize(physicalBindings);
        if (role != ApplicationRole.WORKER) {
            assertThat(context.getBeansOfType(RunContinuationUseCase.class).values())
                    .singleElement().isInstanceOf(RoutedRunContinuation.class);
        }
        if (role == ApplicationRole.API) {
            assertThat(context.getBeansOfType(RunWorkerAdapter.class).values()).singleElement().isInstanceOf(RunWorkerWakeRouter.class);
            assertThat(context.getBeansOfType(RunOwnerLifecycle.class).values()).singleElement().isInstanceOf(WorkerHttpClient.class);
            assertThat(context.getBeansOfType(TakeoverActions.class).values()).singleElement().isInstanceOf(RoutedTakeover.class);
            assertThat(context.getBeansOfType(GateConversationActions.class)).containsOnlyKeys("routedGateConversation");
            assertThat(context.getBeansOfType(DebugContinuationPublicCommands.class).values())
                    .singleElement().isInstanceOf(RoutedDebugContinuation.class);
            assertThat(context.getBeansOfType(RunFailureSnapshotUseCase.class).values())
                    .singleElement().isInstanceOf(RoutedFailureSnapshots.class);
            assertThat(context.getBeansOfType(RunFailureSnapshotAvailability.class).values())
                    .singleElement().isInstanceOf(RoutedRunFailureSnapshotAvailability.class);
            assertThat(context.getBeansOfType(WorkerModelCatalogRefresh.class).values())
                    .singleElement().isInstanceOf(WorkerModelCatalogClient.class);
        } else {
            assertThat(context.getBeansOfType(RunWorkerAdapter.class))
                    .containsOnlyKeys("localOwnedRunWakeAdapter", "ownedRunDispatcher");
            assertThat(context.getBean(RunWorkerAdapter.class)).isSameAs(context.getBean("localOwnedRunWakeAdapter"));
            for (Class<?> remote : List.of(WorkerHttpClient.class, WorkerAssistantConversationClient.class,
                    WorkerDebugContinuationClient.class, WorkerFailureSnapshotClient.class,
                    WorkerGateConversationClient.class, WorkerModelCatalogClient.class)) {
                assertThat(context.getBeansOfType(remote)).isEmpty();
            }
            assertThat(context.getBeansOfType(WorkerModelCatalogRefresh.class).values())
                    .singleElement().isInstanceOf(WorkerModelDiscovery.class);
        }
        if (role == ApplicationRole.STANDALONE) {
            assertThat(context.getBeansOfType(RunOwnerLifecycle.class).values()).singleElement().isInstanceOf(LocalRunOwnerLifecycle.class);
            assertThat(context.getBeansOfType(TakeoverActions.class)).containsOnlyKeys("standaloneTakeover");
            assertThat(context.getBeansOfType(GateConversationActions.class)).containsOnlyKeys("localGateConversation");
            assertThat(context.getBeansOfType(DebugContinuationPublicCommands.class).values())
                    .singleElement().isInstanceOf(DebugContinuationService.class);
            assertThat(context.getBeansOfType(RunFailureSnapshotUseCase.class).values())
                    .singleElement().isInstanceOf(FailureSnapshotService.class);
            assertThat(context.getBeansOfType(RunFailureSnapshotAvailability.class).values())
                    .singleElement().isInstanceOf(FailureSnapshotService.class);
        }
    }

    private static WorkerProcessConfiguration.WorkerProcessResources processFixture(Path workspace, UUID volume, String worker) {
        try {
            var lease = WorkerWorkspaceLease.acquire(workspace, volume, worker);
            try {
                lease.bindWorkspace(null, false);
                var tickets = new LaunchTicketStore(lease.launchDirectory(), volume, worker, new ObjectMapper());
                var processes = new WorkerRunProcesses(lease, volume, new Identity(worker, UUID.randomUUID()),
                        new ManagedProcessController(tickets, mock(ManagedProcessController.PlatformProcessGroups.class)));
                return new WorkerProcessConfiguration.WorkerProcessResources(workspace, lease, processes);
            } catch (Exception failure) {
                lease.close();
                throw failure;
            }
        } catch (Exception failure) {
            throw new IllegalStateException("Prepare isolated worker process fixture", failure);
        }
    }

    private static void inventory(String label, ConfigurableApplicationContext context) {
        var factory = context.getBeanFactory();
        Arrays.stream(factory.getBeanDefinitionNames()).sorted().forEach(name -> {
            var definition = factory.getBeanDefinition(name);
            Class<?> type = factory.getType(name, false);
            if (type == null) {
                return;
            }
            Class<?> source = definition.getFactoryBeanName() == null ? null : factory.getType(definition.getFactoryBeanName(), false);
            if (!type.getName().startsWith("ru.hgd.sdlc.") && (source == null || !source.getName().startsWith("ru.hgd.sdlc."))) {
                return;
            }
            Object singleton = factory.getSingleton(name);
            Class<?> implementation = singleton == null ? type : AopUtils.getTargetClass(singleton);
            // Generated lambda class suffixes vary between JVMs. The declared factory signature identifies the bean.
            Class<?> declaredType = definition.getResolvableType().resolve(type);
            String className = implementation.isSynthetic() ? declaredType.getName() : ClassUtils.getUserClass(implementation).getName();
            className = className.replaceAll("/0x[0-9a-f]+", "");
            var dependencies = factory.getDependenciesForBean(name);
            Arrays.sort(dependencies);
            for (int i = 0; i < dependencies.length; i++) {
                dependencies[i] = dependencies[i].replaceAll("AnnotationConfigServletWebServerApplicationContext@[0-9a-f]+",
                        "AnnotationConfigServletWebServerApplicationContext");
            }
            row(label, "bean", name, className, value(definition.getBeanClassName()),
                    value(definition.getFactoryBeanName()), value(definition.getFactoryMethodName()),
                    Boolean.toString(definition.isPrimary()), String.join(",", dependencies));
        });
        context.getBeansOfType(RequestMappingHandlerMapping.class).forEach((name, mappings) -> mappings.getHandlerMethods().forEach((mapping, handler) -> {
            if (handler.getBeanType().getName().startsWith("ru.hgd.sdlc.")) {
                row(label, "route", name, mapping.toString(), handler.getBeanType().getName(), handler.getMethod().getName());
            }
        }));
        context.getBeansOfType(RouterFunction.class).forEach((name, route) -> row(label, "router", name,
                route.toString().replaceAll("/0x[0-9a-f]+@[0-9a-f]+", "").replaceAll("\\$\\$Lambda/[0-9]+", "\\$\\$Lambda")));
        context.getBeansOfType(SecurityFilterChain.class).forEach((name, chain) -> row(label, "security", name,
                chain.getFilters().stream().map(filter -> filter.getClass().getName()).reduce((a, b) -> a + "," + b).orElse("")));
        context.getBeansOfType(ScheduledJobHandler.class).forEach((name, handler) -> row(label, "handler", name, handler.job().name()));
        context.getBeansOfType(ScheduledTaskHolder.class).forEach((name, holder) -> row(label, "scheduled", name,
                Integer.toString(holder.getScheduledTasks().size())));
        context.getBean(JobRegistry.class).registrations().forEach(registration -> row(label, "job", registration.job().name()));
        context.getBean(EntityManagerFactory.class).getMetamodel().getEntities().forEach(entity -> row(label, "entity", entity.getJavaType().getName()));
    }

    private static String value(String value) {
        return value == null ? "" : value;
    }

    private static void row(String label, String... columns) {
        System.out.println("COMPOSITION_INVENTORY\t" + label + "\t" + String.join("\t", columns).replace('\n', ' '));
    }
}
