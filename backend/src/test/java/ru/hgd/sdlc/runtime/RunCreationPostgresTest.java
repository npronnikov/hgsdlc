package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.service.RunScheduleService;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleOverlapStrategy;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real independent PostgreSQL transactions; also inherits the schedule/runtime regression suite. */
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
class RunCreationPostgresTest extends RunScheduleRuntimeIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired RunScheduleService schedules;
    @Autowired PlatformTransactionManager transactionManager;
    @SpyBean ExecutionRunScheduleRepository schedulePort;
    @SpyBean RuntimeCommandService commands;

    @Override
    protected void resetRuntimeData() {
        // PostgreSQL intentionally forbids deleting published catalog versions.
        // This database belongs exclusively to this disposable test container.
        jdbcTemplate.execute("TRUNCATE flows CASCADE");
        super.resetRuntimeData();
    }

    @Test
    void rollbackAfterRunInsertRollsBackBindingsAuditAndScheduleWithoutDispatch() {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        int runsBefore = jdbcTemplate.queryForObject("select count(*) from runs", Integer.class);
        int auditsBefore = jdbcTemplate.queryForObject("select count(*) from audit_events", Integer.class);
        doAnswer(call -> {
            RunScheduleEntity value = call.getArgument(0);
            if (value.getLastRunId() != null) { throw new IllegalStateException("injected finalization failure"); }
            return call.callRealMethod();
        }).when(schedulePort).save(any());
        assertThrows(IllegalStateException.class, () -> schedules.triggerNow(schedule.getId()));
        assertEquals(runsBefore, jdbcTemplate.queryForObject("select count(*) from runs", Integer.class));
        assertEquals(auditsBefore, jdbcTemplate.queryForObject("select count(*) from audit_events", Integer.class));
        assertNull(schedulePort.findById(schedule.getId()).orElseThrow().getLastRunId());
        verify(commands, never()).dispatchStartRun(any());
    }

    @Test
    void workerSeesCommittedRunAndScheduleAndTriggerPreservesCronCursor() {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        var read = new TransactionTemplate(transactionManager);
        read.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        doAnswer(call -> {
            var id = call.getArgument(0, java.util.UUID.class);
            read.execute(status -> {
                assertTrue(runRepository.findById(id).isPresent());
                assertEquals(id, schedulePort.findById(schedule.getId()).orElseThrow().getLastRunId());
                return null;
            });
            return null;
        }).when(commands).dispatchStartRun(any());
        schedules.triggerNow(schedule.getId());
        verify(commands).dispatchStartRun(any());
        assertEquals(schedule.getNextFireAt(), schedulePort.findById(schedule.getId()).orElseThrow().getNextFireAt());
    }

    @Test
    void pauseDuringPreparationPreventsFinalization() {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        doAnswer(call -> {
            Object prepared = call.callRealMethod();
            schedules.pause(schedule.getId());
            return prepared;
        }).when(commands).prepareRun(any(), isNull());
        schedules.triggerNow(schedule.getId());
        assertNull(schedulePort.findById(schedule.getId()).orElseThrow().getLastRunId());
        verify(commands, never()).dispatchStartRun(any());
    }

    @Test
    void configurationSavePreservesStatusWrittenAfterItWasRead() throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        var runId = java.util.UUID.randomUUID();
        schedule.setLastRunId(runId);
        schedule.setLastRunStatus("running");
        schedulePort.save(schedule);
        var tx = new TransactionTemplate(transactionManager);
        try (var worker = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            tx.execute(status -> {
                var stale = schedulePort.findById(schedule.getId()).orElseThrow();
                try {
                    worker.submit(() -> tx.execute(other -> schedulePort.updateLastRunStatusIfLastRunMatches(
                            schedule.getId(), runId, "failed", java.time.Instant.now()))).get(10, java.util.concurrent.TimeUnit.SECONDS);
                } catch (Exception ex) { throw new RuntimeException(ex); }
                stale.setCronExpr("0 0 * * * *");
                schedulePort.save(stale);
                return null;
            });
        }
        var saved = schedulePort.findById(schedule.getId()).orElseThrow();
        assertEquals("failed", saved.getLastRunStatus());
        assertEquals("0 0 * * * *", saved.getCronExpr());
    }
}
