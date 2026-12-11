package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@Testcontainers(disabledWithoutDocker = true)
class WorkerV2ModuleContextPostgresTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @TempDir
    Path root;

    @Test
    void productionRoleRegistersReadyAndElectsOneScheduleLeaderOnPostgres() throws Exception {
        UUID volume = UUID.randomUUID();
        Files.writeString(root.resolve(".hgsdlc-volume-id"), volume.toString());
        int port;
        try (var socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            port = socket.getLocalPort();
        }
        URI endpoint = URI.create("http://127.0.0.1:" + port);
        var application = SpringApplication.from(WorkerApplication::main).with(ProcessFixture.class).run(
                "--spring.profiles.active=prod,postgres",
                "--spring.config.import=classpath:scm-defaults.properties",
                "--server.address=127.0.0.1",
                "--app.version=99.1.0",
                "--server.port=" + port,
                "--spring.datasource.url=" + DATABASE.getJdbcUrl(),
                "--spring.datasource.username=" + DATABASE.getUsername(),
                "--spring.datasource.password=" + DATABASE.getPassword(),
                "--spring.jpa.hibernate.ddl-auto=validate",
                "--runtime.external-gate.secret-store-encryption-key=" + Base64.getEncoder().encodeToString(new byte[32]),
                "--management.endpoint.health.probes.enabled=true",
                "--management.endpoint.health.group.readiness.include=readinessState,db,workerWriterFence",
                "--hgsdlc.worker.id=worker-role-postgres",
                "--hgsdlc.worker.workspace-root=" + root,
                "--hgsdlc.worker.workspace-volume-id=" + volume,
                "--hgsdlc.worker.execution-profile-key=role-test",
                "--hgsdlc.worker.endpoint=" + endpoint);
        try (var context = (ServletWebServerApplicationContext) application.getApplicationContext()) {
            var session = context.getBean(WorkerRegistrationSession.class);
            var registry = context.getBean(WorkerRegistryRepository.class);
            assertThat(session.acceptsWork()).isTrue();
            var owner = registry.findByWorkerId(session.identity().workerId()).orElseThrow();
            assertThat(owner.state()).isEqualTo(State.READY);
            assertThat(owner.registration().identity()).isEqualTo(session.identity());
            assertThat(owner.settingsAppliedRevision()).isNotNull();
            assertThat(context.getBean(RunScheduleDispatchJob.class)).isNotNull();
            assertThat(context.getBean(WorkerScheduleLeadership.class).isCurrentLeader()).isTrue();

            try (var http = HttpClient.newHttpClient()) {
                var response = http.send(HttpRequest.newBuilder(endpoint.resolve("/actuator/health/readiness"))
                        .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(context.getBean(ObjectMapper.class).readTree(response.body()).path("status").asText())
                        .isEqualTo("UP");
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ProcessFixture {
        @Bean
        static BeanFactoryPostProcessor removeNativeLauncher() {
            return beans -> ((BeanDefinitionRegistry) beans).removeBeanDefinition("workerProcessResources");
        }

        @Bean(destroyMethod = "close")
        WorkerWorkspaceLease fixtureLease(Environment environment) throws Exception {
            Path root = Path.of(environment.getRequiredProperty("hgsdlc.worker.workspace-root"));
            UUID volume = environment.getRequiredProperty("hgsdlc.worker.workspace-volume-id", UUID.class);
            var lease = WorkerWorkspaceLease.acquire(root, volume, environment.getRequiredProperty("hgsdlc.worker.id"));
            try {
                lease.bindWorkspace(null, false);
                return lease;
            } catch (Exception failure) {
                lease.close();
                throw failure;
            }
        }

        @Bean
        WorkerProcessConfiguration.WorkerProcessResources fixtureProcesses(Environment environment,
                WorkerWorkspaceLease lease, ObjectMapper mapper) throws Exception {
            Path root = Path.of(environment.getRequiredProperty("hgsdlc.worker.workspace-root"));
            UUID volume = environment.getRequiredProperty("hgsdlc.worker.workspace-volume-id", UUID.class);
            var identity = new Identity(environment.getRequiredProperty("hgsdlc.worker.id"), UUID.randomUUID());
            var tickets = new LaunchTicketStore(lease.launchDirectory(), volume, identity.workerId(), mapper);
            var processGroups = mock(ManagedProcessController.PlatformProcessGroups.class);
            return new WorkerProcessConfiguration.WorkerProcessResources(root, lease,
                    new WorkerRunProcesses(lease, volume, identity, new ManagedProcessController(tickets, processGroups)));
        }
    }
}
