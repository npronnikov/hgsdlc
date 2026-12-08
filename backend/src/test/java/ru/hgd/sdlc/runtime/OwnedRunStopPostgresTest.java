package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopHandler;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.net.URI;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({RuntimeIntegrationTestConfig.class, OwnedRunStopService.class})
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
class OwnedRunStopPostgresTest extends RuntimeIntegrationTestBase {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.change-log",
                () -> "classpath:db/changelog/test-worker-execution-v2-schema.yaml");
    }

    @Autowired OwnedRunStopService stops;
    @Autowired WorkerRegistryRepository registry;
    @Autowired RunWorkerQueueRepository queue;
    @Autowired RunStateTxService state;

    @Test
    void workerUsesDurableStopOnlyAfterEveryWriterExitsAndClosesGateAndAttemptInOneCommit() {
        var worker = new Identity("worker-a", UUID.randomUUID());
        assertTrue(registry.insertStarting(new Registration(worker, URI.create("http://worker-a:8080"),
                tempDir.toString(), "qwen", 1)));
        jdbcTemplate.update("UPDATE run_workers SET settings_applied_revision = 7 WHERE worker_id = ?", worker.workerId());
        assertTrue(registry.markReady(worker, 7));

        var run = UUID.randomUUID();
        var attempt = UUID.randomUUID();
        var gate = UUID.randomUUID();
        var now = OffsetDateTime.now();
        jdbcTemplate.update("""
                INSERT INTO runs(id, worker_id, project_id, target_branch, flow_canonical_name, flow_snapshot_json,
                    status, current_node_id, feature_request, created_by, created_at, work_branch, gate_mode,
                    launch_source, publish_status)
                VALUES (?, ?, ?, 'main', 'fixture@1', '{}', 'STOPPING', 'input', 'fixture', 'test', ?, 'work',
                    'REQUIRE_ALL_GATES', 'RUN_CONSOLE', 'PENDING')
                """, run, worker.workerId(), UUID.randomUUID(), now);
        jdbcTemplate.update("""
                INSERT INTO node_executions(id, run_id, node_id, node_kind, attempt_no, status, started_at)
                VALUES (?, ?, 'input', 'human_input', 1, 'WAITING_GATE', ?)
                """, attempt, run, now);
        jdbcTemplate.update("""
                INSERT INTO gate_instances(id, run_id, node_execution_id, node_id, gate_kind, status, opened_at)
                VALUES (?, ?, ?, 'input', 'HUMAN_INPUT', 'AWAITING_INPUT', ?)
                """, gate, run, attempt, now);

        state.failRun(run, "LATE_RESULT", "The worker already received Stop");
        assertEquals(RunStatus.STOPPING, runRepository.findStatusById(run).orElseThrow());

        var writersExited = new AtomicBoolean();
        var cleaned = new AtomicBoolean();
        var acp = mock(AcpProcessLifecyclePort.class);
        doAnswer(call -> {
            assertEquals(RunStatus.STOPPING, runRepository.findStatusById(run).orElseThrow());
            if (!cleaned.getAndSet(true)) {
                jdbcTemplate.update("UPDATE runs SET resource_version = resource_version + 1 WHERE id = ?", run);
            }
            return null;
        }).when(acp).stop(run, "run cancelled");
        var handler = new OwnedRunStopHandler(Runnable::run, (work, timeout) -> {
            assertEquals(attempt, work.attemptId());
            return writersExited.get();
        }, acp, stops, Duration.ofSeconds(1));
        var dispatcher = new OwnedRunDispatcher(worker, queue, () -> true, Runnable::run,
                work -> { throw new AssertionError("STOPPING cannot advance the Run"); }, handler);

        dispatcher.wake(run);
        assertEquals(RunStatus.STOPPING, runRepository.findStatusById(run).orElseThrow());
        assertEquals("AWAITING_INPUT", jdbcTemplate.queryForObject("SELECT status FROM gate_instances WHERE id = ?", String.class, gate));
        assertEquals("WAITING_GATE", jdbcTemplate.queryForObject("SELECT status FROM node_executions WHERE id = ?", String.class, attempt));

        writersExited.set(true);
        dispatcher.wake(run);
        assertTrue(cleaned.get());
        assertEquals(RunStatus.STOPPING, runRepository.findStatusById(run).orElseThrow());
        dispatcher.wake(run);
        dispatcher.wake(run);
        assertEquals(RunStatus.CANCELLED, runRepository.findStatusById(run).orElseThrow());
        assertEquals("CANCELLED", jdbcTemplate.queryForObject("SELECT status FROM gate_instances WHERE id = ?", String.class, gate));
        assertEquals("CANCELLED", jdbcTemplate.queryForObject("SELECT status FROM node_executions WHERE id = ?", String.class, attempt));
        assertNotNull(runRepository.findById(run).orElseThrow().getFinishedAt());
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id = ? AND event_type = 'run_cancelled'
                """, Integer.class, run));
    }
}
