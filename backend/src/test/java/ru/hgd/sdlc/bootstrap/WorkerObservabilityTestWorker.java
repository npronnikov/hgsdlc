package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.MacOsProcessGroups;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimeStatusPort;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record WorkerObservabilityTestWorker(ConfigurableApplicationContext context, Identity identity,
                                            Path logFile, WorkerWorkspaceLease lease) implements AutoCloseable {
    public static WorkerObservabilityTestWorker start(Path directory, String name, int count,
            String databaseUrl, String databaseUser, String databasePassword) throws Exception {
        Path root = Files.createDirectory(directory.resolve(name)).toRealPath();
        UUID volume = UUID.randomUUID();
        Files.writeString(root.resolve(".hgsdlc-volume-id"), volume.toString());
        var identity = new Identity(name, UUID.randomUUID());
        var lease = WorkerWorkspaceLease.acquire(root, volume, name);
        var file = root.resolve("app.log");
        Files.writeString(file, name + "-only\n");
        try {
            var tickets = new LaunchTicketStore(lease.launchDirectory(), volume, name, new ObjectMapper());
            var processes = new WorkerRunProcesses(lease, volume, identity,
                    new ManagedProcessController(tickets, new MacOsProcessGroups(tickets)));
            var resources = new WorkerProcessConfiguration.WorkerProcessResources(root, lease, processes);
            int port;
            try (var reservation = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
                port = reservation.getLocalPort();
            }
            var context = new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test")
                    .initializers(application -> application.addBeanFactoryPostProcessor(beans -> {
                        var definitions = (BeanDefinitionRegistry) beans;
                        definitions.removeBeanDefinition("workerProcessResources");
                        beans.registerSingleton("workerProcessResources", resources);
                        definitions.removeBeanDefinition("acpRuntimeStatusService");
                        beans.registerSingleton("acpRuntimeStatusService", (AcpRuntimeStatusPort) () ->
                                new AcpRuntimeStatusSnapshot(10, count, 0, 0, Map.of(), List.of()));
                        definitions.removeBeanDefinition("diskSpacePort");
                        beans.registerSingleton("diskSpacePort", (DiskSpacePort) workspace -> {
                            if (!workspace.equals(root)) {
                                throw new IllegalStateException("Live disk request used the wrong worker root");
                            }
                            return new DiskSpacePort.DiskSpace(count * 100L, 1000L);
                        });
                    }))
                    .run("--server.address=127.0.0.1", "--server.port=" + port,
                            "--spring.datasource.url=" + databaseUrl,
                            "--spring.datasource.username=" + databaseUser,
                            "--spring.datasource.password=" + databasePassword,
                            "--spring.jmx.enabled=false", "--runtime.app-logs.poll-millis=100",
                            "--logging.file.name=" + file, "--hgsdlc.application.role=worker",
                            "--hgsdlc.worker.enabled=true", "--hgsdlc.worker.schema-v2.enabled=true",
                            "--hgsdlc.worker.execution-profile-key=test",
                            "--hgsdlc.worker.endpoint=http://127.0.0.1:" + port);
            return new WorkerObservabilityTestWorker(context, identity, file, lease);
        } catch (Exception | Error failure) {
            lease.close();
            throw failure;
        }
    }

    @Override
    public void close() throws IOException {
        try {
            context.close();
        } finally {
            lease.close();
        }
    }
}
