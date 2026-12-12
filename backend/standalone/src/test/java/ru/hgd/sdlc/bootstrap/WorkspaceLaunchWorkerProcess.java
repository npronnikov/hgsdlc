package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.core.env.Environment;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.MacOsProcessGroups;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Runs the existing dispatcher in a separate JVM before the module-only fixtures read its Run. */
class WorkspaceLaunchWorkerProcess {
    public static void main(String[] args) throws IOException {
        var context = new SpringApplicationBuilder(HgdSdlcApplication.class)
                .initializers(application -> application.addBeanFactoryPostProcessor(beans -> {
                    var definitions = (BeanDefinitionRegistry) beans;
                    definitions.removeBeanDefinition("workerProcessResources");
                    beans.registerSingleton("workerProcessResources", openMacWorkspace(application.getEnvironment()));
                }))
                .run(args);
        if (!context.getBean(WorkerRegistrationSession.class).acceptsWork()) {
            context.close();
            throw new IllegalStateException("The launch worker is not ready");
        }
        Files.createFile(Path.of(context.getEnvironment().getRequiredProperty("hgsdlc.workspace-fixture.ready-file")));
    }

    private static WorkerProcessConfiguration.WorkerProcessResources openMacWorkspace(Environment environment) {
        try {
            Path root = Path.of(environment.getRequiredProperty("hgsdlc.worker.workspace-root")).toRealPath();
            UUID volume = UUID.fromString(environment.getRequiredProperty("hgsdlc.worker.workspace-volume-id"));
            var identity = new Identity(environment.getRequiredProperty("hgsdlc.worker.id"), UUID.randomUUID());
            var lease = WorkerWorkspaceLease.acquire(root, volume, identity.workerId());
            try {
                lease.bindWorkspace(null, false);
                var tickets = new LaunchTicketStore(lease.launchDirectory(), volume, identity.workerId(), new ObjectMapper());
                var processes = new WorkerRunProcesses(lease, volume, identity,
                        new ManagedProcessController(tickets, new MacOsProcessGroups(tickets)));
                return new WorkerProcessConfiguration.WorkerProcessResources(root, lease, processes);
            } catch (IOException | RuntimeException | Error failure) {
                try {
                    lease.close();
                } catch (IOException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
                throw failure;
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot prepare the launch worker workspace", failure);
        }
    }
}
