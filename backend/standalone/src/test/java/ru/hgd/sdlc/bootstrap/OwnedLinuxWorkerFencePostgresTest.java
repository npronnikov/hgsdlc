package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicket;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.PreviousWriterFence;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.service.WorkerOperatorRecovery;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@EnabledOnOs(OS.LINUX)
@EnabledIfSystemProperty(named = "hgsdlc.test.native-postgres.url", matches = ".+")
@EnabledIfSystemProperty(named = "hgsdlc.test.s5.volume-root", matches = ".+")
@ActiveProfiles("test")
@DirtiesContext
@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.application.role=standalone", "hgsdlc.worker.id=linux-fence-test",
        "hgsdlc.worker.execution-profile-key=local", "hgsdlc.worker.endpoint=http://127.0.0.1:8080",
        "hgsdlc.worker.operator-recovery-enabled=true"
})
class OwnedLinuxWorkerFencePostgresTest {
    private static final String WORKER_ID = "linux-fence-test";
    private static final UUID VOLUME_ID = UUID.fromString("65e57fd1-861a-42fc-948d-d0b90ade1665");
    private static final UUID PREDECESSOR = UUID.fromString("48814409-b2db-459c-a250-0beea76bd231");
    private static final UUID STOPPING_RUN = UUID.randomUUID();
    private static final UUID RUNNING_RUN = UUID.randomUUID();
    private static final UUID LAUNCH = UUID.randomUUID();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        var volume = volume();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), VOLUME_ID.toString());
        var mapper = new ObjectMapper();
        try (var lease = WorkerWorkspaceLease.acquire(volume, VOLUME_ID, WORKER_ID)) {
            var tickets = new LaunchTicketStore(lease.launchDirectory(), VOLUME_ID, WORKER_ID, mapper);
            var fence = new PreviousWriterFence(lease.launchDirectory().resolveSibling("generations"),
                    VOLUME_ID, WORKER_ID, mapper);
            fence.recordActive(PREDECESSOR);
            tickets.persist(new LaunchTicket(VOLUME_ID, WORKER_ID, PREDECESSOR, STOPPING_RUN, LAUNCH,
                    volume.toRealPath(), null, null));
        }
        var dataSource = new DriverManagerDataSource(System.getProperty("hgsdlc.test.native-postgres.url"),
                System.getProperty("hgsdlc.test.native-postgres.username"),
                System.getProperty("hgsdlc.test.native-postgres.password", System.getenv("HGSDLC_TEST_NATIVE_POSTGRES_PASSWORD")));
        WorkerSchemaTestDatabase.migrate(dataSource);
        WorkerSchemaTestDatabase.setHeartbeatInterval(dataSource, Duration.ofMillis(200));
        registry.add("spring.datasource.url", () -> System.getProperty("hgsdlc.test.native-postgres.url"));
        registry.add("spring.datasource.username", () -> System.getProperty("hgsdlc.test.native-postgres.username"));
        registry.add("spring.datasource.password", () -> System.getProperty("hgsdlc.test.native-postgres.password",
                System.getenv("HGSDLC_TEST_NATIVE_POSTGRES_PASSWORD")));
        registry.add("hgsdlc.worker.workspace-root", volume::toString);
        registry.add("hgsdlc.worker.workspace-volume-id", VOLUME_ID::toString);
    }

    private static Path volume() {
        return Path.of(System.getProperty("hgsdlc.test.s5.volume-root"));
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    WorkerWriterFenceHealthIndicator health;

    @Autowired
    WorkerProcessConfiguration.WorkerProcessResources resources;

    @Autowired
    WorkerOperatorRecovery operatorRecovery;

    @Test
    void replacementRemainsStartingUntilAnOperatorConfirmsTheExactPredecessor() throws Exception {
        insertRun(STOPPING_RUN, "STOPPING");
        insertRun(RUNNING_RUN, "RUNNING");
        Path launch = resources.lease().launchDirectory().resolve(LAUNCH + ".json");
        Path active = launch.getParent().resolveSibling("generations").resolve(PREDECESSOR + ".json");
        await().during(Duration.ofMillis(600)).atMost(Duration.ofSeconds(4)).untilAsserted(() -> {
            assertThat(workerState()).isEqualTo("STARTING");
            assertThat(runState(STOPPING_RUN)).isEqualTo("STOPPING");
            assertThat(runState(RUNNING_RUN)).isEqualTo("RUNNING");
            assertThat(health.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
            assertThat(launch).isRegularFile();
            assertThat(active).content().contains("ACTIVE");
        });

        var saved = operatorRecovery.confirm(WORKER_ID, resources.processes().identity().incarnationId(), PREDECESSOR,
                "Verified the previous container stopped", UUID.randomUUID(), "Operator");
        assertThat(saved.predecessorIncarnationId()).isEqualTo(PREDECESSOR);

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            assertThat(workerState()).isEqualTo("READY");
            assertThat(runState(STOPPING_RUN)).isEqualTo("CANCELLED");
            assertThat(runState(RUNNING_RUN)).isEqualTo("CRASHED");
            assertThat(health.health().getStatus()).isEqualTo(Status.UP);
            assertThat(launch).doesNotExist();
            assertThat(active).content().contains("CLEAN");
        });
    }

    private String workerState() {
        return jdbc.queryForObject("SELECT state FROM run_workers WHERE worker_id = ?", String.class, WORKER_ID);
    }

    private String runState(UUID runId) {
        return jdbc.queryForObject("SELECT status FROM runs WHERE id = ?", String.class, runId);
    }

    private void insertRun(UUID runId, String status) {
        var now = OffsetDateTime.now();
        jdbc.update("""
                INSERT INTO runs(id, worker_id, project_id, target_branch, flow_canonical_name, flow_snapshot_json,
                    status, current_node_id, feature_request, created_by, created_at, work_branch, gate_mode,
                    launch_source, publish_status)
                VALUES (?, ?, ?, 'main', 'fixture@1', '{}', ?, 'input', 'fixture', 'test', ?, 'work',
                    'REQUIRE_ALL_GATES', 'RUN_CONSOLE', 'PENDING')
                """, runId, WORKER_ID, UUID.randomUUID(), status, now);
        jdbc.update("""
                INSERT INTO node_executions(id, run_id, node_id, node_kind, attempt_no, status, started_at)
                VALUES (?, ?, 'input', 'human_input', 1, 'RUNNING', ?)
                """, UUID.randomUUID(), runId, now);
    }
}
