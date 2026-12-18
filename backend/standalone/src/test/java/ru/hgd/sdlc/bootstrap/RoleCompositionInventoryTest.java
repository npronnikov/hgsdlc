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
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.assistant.port.out.AssistantEventPublisher;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.RunEventPublisher;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.scheduler.SchedulerEngine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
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
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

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
            assertThat(context.getBean(RuntimeStartupAdmission.class).isReady()).isTrue();
            assertThat(context.getBeanNamesForType(ResolvableType.forClassWithGenerics(
                    ApplicationListener.class, ApplicationReadyEvent.class))).containsExactly("runtimeLaunchAdmission");
            var admissionDefinition = context.getBeanFactory().getBeanDefinition("runtimeLaunchAdmission");
            assertThat(context.getType(admissionDefinition.getFactoryBeanName())).isEqualTo(RuntimeStartupConfiguration.class);
            assertThat(context.getBeansOfType(EntityManagerFactory.class)).hasSize(1);
            assertThat(context.getBeansOfType(PlatformTransactionManager.class)).hasSize(1);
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
            assertThat(context.getBeansOfType(SchedulerEngine.class)).hasSize(scheduler && role != ApplicationRole.WORKER ? 1 : 0);
            assertThat(context.getBeansOfType(WorkerSchedulerReceiver.class)).hasSize(scheduler && role != ApplicationRole.API ? 1 : 0);
            assertThat(context.getBeansOfType(WorkerRegistrationSession.class)).hasSize(role == ApplicationRole.API ? 0 : 1);
            inventory(label, context);
        } finally {
            if (resources != null) {
                resources.lease().close();
            }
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
