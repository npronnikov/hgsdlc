package ru.hgd.sdlc.bootstrap;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Isolated database and workspace fixtures shared by complete Standalone, API and Worker tests. */
public class StandaloneTestEnvironment implements ApplicationContextInitializer<GenericApplicationContext> {
    /** CI supplies the native binary. Local composition tests only need the startup handshake. */
    public static Path standaloneSupervisor(Path directory) throws IOException {
        String configured = System.getProperty("hgsdlc.process-supervisor.path", "");
        if (!configured.isBlank()) {
            return Path.of(configured).toAbsolutePath();
        }
        var stub = Files.writeString(directory.resolve("supervisor"), """
                #!/bin/sh
                test "$#" -eq 2 && test "$1" = self-check && test "$2" = off
                """);
        return Files.setPosixFilePermissions(stub, PosixFilePermissions.fromString("rwx------"));
    }

    static String workerProfile() {
        try {
            var directory = Files.createTempDirectory("worker-agents-");
            directory.toFile().deleteOnExit();
            // Context-only fixtures must never contact an external service.
            return workerProfile(directory, "https://gateway.invalid", "").toString();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Path workerProfile(Path directory, String gateway, String caFile) throws IOException {
        var key = Files.writeString(directory.resolve("test-key"), UUID.randomUUID().toString());
        key.toFile().deleteOnExit();
        var profile = Files.writeString(directory.resolve("profile.yaml"), """
                qwen: {connection: {baseUrl: %1$s, apiKeyFile: test-key, defaultModel: fixture-model%2$s}}
                codex: {connection: {baseUrl: %1$s/v1, apiKeyFile: test-key, defaultModel: fixture-model%2$s}}
                """.formatted(gateway, caFile.isEmpty() ? "" : ", caFile: " + caFile));
        profile.toFile().deleteOnExit();
        return profile;
    }

    static void configureWorkerProfile(ConfigurableApplicationContext context) {
        TestPropertyValues.of("HGSDLC_AGENT_PROFILE_FILE=" + workerProfile(),
                "HGSDLC_AGENT_AUTH_MODE=profile").applyTo(context);
    }

    public static SpringApplicationBuilder application(Class<?> root) {
        ApplicationRole role;
        if (root == ApiApplication.class) {
            role = ApplicationRole.API;
        } else if (root == WorkerApplication.class) {
            role = ApplicationRole.WORKER;
        } else if (root == HgdSdlcApplication.class) {
            role = ApplicationRole.STANDALONE;
        } else {
            throw new IllegalArgumentException("Expected a production application root: " + root.getName());
        }
        var builder = RoleApplication.builder(root, role).profiles("test").properties("hgsdlc.scheduler.enabled=false");
        if (role == ApplicationRole.WORKER) {
            builder.initializers(StandaloneTestEnvironment::configureWorkerProfile);
        }
        return builder;
    }

    static ConfigurableApplicationContext startPersistentContext(String database, String username, String password, Path workspace) {
        return startPersistentContext(database, username, password, workspace, "");
    }

    static ConfigurableApplicationContext startPersistentContext(String database, String username, String password, Path workspace,
            String workerId) {
        return application(HgdSdlcApplication.class)
                .run("--server.port=0", "--spring.datasource.url=" + database,
                        "--spring.datasource.username=" + username, "--spring.datasource.password=" + password,
                        "--hgsdlc.application.role=standalone", "--hgsdlc.worker.workspace-root=" + workspace,
                        "--hgsdlc.worker.id=" + workerId, "--hgsdlc.worker.standalone-id=worker_solo",
                        "--hgsdlc.worker.workspace-volume-id=",
                        "--catalog.seed.repo-url=");
    }

    public static WorkerWorkspaceLease workspaceLease(ConfigurableApplicationContext context) {
        var resources = context.getBeanProvider(WorkerProcessConfiguration.WorkerProcessResources.class).getIfAvailable();
        return resources == null ? null : resources.lease();
    }

    static WorkerProcessConfiguration.WorkerProcessResources processResources(Path workspace, String workerId) {
        var lease = mock(WorkerWorkspaceLease.class);
        var processes = mock(WorkerRunProcesses.class);
        when(lease.verifyMountedVolume()).thenReturn(true);
        when(processes.previousWritersGone()).thenReturn(true);
        when(processes.identity()).thenReturn(new Identity(workerId, UUID.randomUUID()));
        when(processes.activities()).thenReturn(new RunActivityRegistry());
        return new WorkerProcessConfiguration.WorkerProcessResources(workspace, lease, processes);
    }

    @Override
    public void initialize(GenericApplicationContext context) {
        try {
            var workspace = Files.createTempDirectory("hgsdlc-test-");
            var role = ApplicationRole.read(context.getEnvironment());
            if (role == ApplicationRole.WORKER) {
                configureWorkerProfile(context);
            }
            var database = new DriverManagerDataSource("jdbc:h2:mem:" + workspace.getFileName()
                    // LOCK_TIMEOUT — ожидание блокировки строки (у H2 по умолчанию 2 с): запись в журнал действий ждёт
                    // голову цепочки, которую до коммита держит транзакция другой нити
                    + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL;LOCK_TIMEOUT=10000", "sa", "");
            var lease = new AtomicReference<WorkerWorkspaceLease>();
            var beans = context.getDefaultListableBeanFactory();
            beans.addBeanPostProcessor(new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (bean instanceof WorkerProcessConfiguration.WorkerProcessResources resources) {
                        lease.set(resources.lease());
                    }
                    return bean;
                }
            });
            // The production process holds the lease for the JVM lifetime. Tests discard the volume after shutdown.
            beans.registerDisposableBean("standaloneTestWorkspace", () -> {
                try {
                    var workspaceLease = lease.get();
                    if (workspaceLease != null) {
                        workspaceLease.close();
                    }
                } finally {
                    try {
                        new JdbcTemplate(database).execute("SHUTDOWN");
                    } finally {
                        FileSystemUtils.deleteRecursively(workspace);
                    }
                }
            });
            try {
                WorkerSchemaTestDatabase.migrate(database);
                WorkerSchemaTestDatabase.setQueuePollInterval(database, Duration.ofHours(1));
                TestPropertyValues.of(
                        "spring.datasource.url=" + database.getUrl(),
                        "hgsdlc.worker.id=",
                        "hgsdlc.worker.standalone-id=worker_solo",
                        "hgsdlc.worker.workspace-root=" + workspace,
                        "hgsdlc.worker.workspace-volume-id=",
                        "catalog.seed.repo-url="
                ).applyTo(context);
                if (role == ApplicationRole.WORKER) {
                    String workerId = "worker-context-test";
                    UUID volumeId = UUID.randomUUID();
                    Files.writeString(workspace.resolve(".hgsdlc-volume-id"), volumeId.toString());
                    TestPropertyValues.of("hgsdlc.worker.id=" + workerId,
                            "hgsdlc.worker.workspace-volume-id=" + volumeId,
                            "hgsdlc.worker.endpoint=http://127.0.0.1:8080").applyTo(context);
                    // Role composition is verified without launching native processes.
                    var resources = processResources(workspace, workerId);
                    context.addBeanFactoryPostProcessor(factory -> {
                        var definition = (AbstractBeanDefinition) factory.getBeanDefinition("workerProcessResources");
                        definition.setInstanceSupplier(() -> resources);
                    });
                }
            } catch (RuntimeException | IOException failure) {
                beans.destroySingleton("standaloneTestWorkspace");
                throw failure;
            }
        } catch (IOException failure) {
            throw new UncheckedIOException("Create standalone test workspace", failure);
        }
    }
}
