package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.port.out.AcpModelCatalogProbe;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public final class CalendarWorkerFixture {
    private CalendarWorkerFixture() {
    }

    public static ConfigurableApplicationContext start(PostgreSQLContainer<?> database, Path workspace, String workerId,
            int advertisedPort) {
        var lease = mock(WorkerWorkspaceLease.class);
        var processes = mock(WorkerRunProcesses.class);
        when(lease.verifyMountedVolume()).thenReturn(true);
        when(processes.previousWritersGone()).thenReturn(true);
        when(processes.identity()).thenReturn(new Identity(workerId, UUID.randomUUID()));
        when(processes.activities()).thenReturn(new RunActivityRegistry());
        var resources = new WorkerProcessConfiguration.WorkerProcessResources(workspace, lease, processes);

        return new SpringApplicationBuilder(WorkerApplication.class).profiles("test", "test-v2")
                .initializers(context -> context.addBeanFactoryPostProcessor(beans -> {
                    var processDefinition = (AbstractBeanDefinition) beans.getBeanDefinition("workerProcessResources");
                    processDefinition.setInstanceSupplier(() -> resources);
                    // The calendar is under test. Leave admitted Runs queued without launching agents.
                    var dispatcherDefinition = (AbstractBeanDefinition) beans.getBeanDefinition("ownedRunDispatcher");
                    dispatcherDefinition.setInstanceSupplier(() -> mock(OwnedRunDispatcher.class));
                    beans.registerSingleton("calendarModelProbe", (AcpModelCatalogProbe) agent -> List.of());
                }))
                .run("--server.address=127.0.0.1", "--server.port=0",
                        "--spring.datasource.url=" + database.getJdbcUrl(),
                        "--spring.datasource.username=" + database.getUsername(),
                        "--spring.datasource.password=" + database.getPassword(),
                        "--spring.config.import=classpath:scm-defaults.properties",
                        "--spring.liquibase.enabled=false", "--spring.jmx.enabled=false", "--hgsdlc.application.role=worker",
                        "--hgsdlc.worker.execution-profile-key=calendar-test", "--hgsdlc.worker.cleanup-enabled=false",
                        "--hgsdlc.worker.endpoint=http://127.0.0.1:" + advertisedPort,
                        "--runtime.scheduler.run-schedules.dispatch-interval-ms=50",
                        "--runtime.scheduler.run-schedules.dispatch-initial-delay-ms=0");
    }
}
