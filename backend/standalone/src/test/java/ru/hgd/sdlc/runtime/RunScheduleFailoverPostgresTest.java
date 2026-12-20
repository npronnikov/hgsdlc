package ru.hgd.sdlc.runtime;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.TestSchedulerJobSelectionConfiguration;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.internal.scheduler.HttpSchedulerWorkerDelivery;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunScheduleState;
import ru.hgd.sdlc.application.scheduling.SchedulerDeliveryAttempt;
import ru.hgd.sdlc.application.scheduling.SchedulerExecutionState;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
@Import(TestSchedulerJobSelectionConfiguration.class)
@SpringBootTest(classes = ApiApplication.class, properties = {
        "hgsdlc.application.role=api",
        "hgsdlc.scheduler.enabled=true",
        "test.scheduler.jobs=run-schedule-dispatch",
        "test.scheduler.calendar-initial-delay=1h",
        "hgsdlc.worker.execution-profile-key=calendar-test"
})
class RunScheduleFailoverPostgresTest extends RuntimeIntegrationTestBase {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        WorkerSchemaTestDatabase.migrate(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired ApplicationContext context;
    @Autowired WorkerRegistryRepository registry;
    @Autowired SchedulerInvocationJournal journal;
    @Autowired SchedulerInvocationExecutor executor;
    @MockBean HttpSchedulerWorkerDelivery schedulerTransport;
    @Autowired OwnedRunScheduleState calendar;
    @Autowired RunWorkerQueueRepository queue;
    @MockBean(name = "apiRunWakeAdapter") RunWorkerAdapter wakeup;

    @Test
    void successorRetainsEarliestOccurrenceAndManualReceiptSurvivesPause() throws Exception {
        assertThat(context.getBeansOfType(RunScheduleDispatchJob.class)).hasSize(1);
        assertThat(context.getBean(JobRegistry.class).registrations()).noneMatch(registration ->
                registration.job().name().equals("run-schedule-dispatch"));
        String repo = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("api-workspace"), repo);
        var project = createProject(repo);
        var flow = createPublishedFlow("calendar-pg", publicationGateFlowYaml("calendar-pg"), "review");
        var firstWorker = register("calendar-0");
        when(schedulerTransport.readyIncarnation(anyString())).thenAnswer(call -> registry.findByWorkerId(call.getArgument(0))
                .filter(row -> row.state() == WorkerRegistryRepository.State.READY)
                .map(row -> row.registration().identity().incarnationId()));
        String token = loginFresh("admin", "admin");
        UUID scheduleId = createSchedule(token, project.getId(), flow.getCanonicalName());

        var committed = new JdbcTemplate(new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        doAnswer(call -> {
            UUID runId = call.getArgument(0);
            assertThat(committed.queryForObject("SELECT count(*) FROM runs WHERE id = ?", Integer.class, runId))
                    .isEqualTo(1);
            assertThat(committed.queryForObject("""
                    SELECT count(*) FROM idempotency_keys
                    WHERE completed_at IS NOT NULL AND CAST(response_json AS text) LIKE ?
                    """, Integer.class, "%" + runId + "%")).isEqualTo(1);
            return null;
        }).when(wakeup).wake(any());
        var initial = trigger(token, scheduleId, "initial-manual");
        UUID blockingRun = UUID.fromString(initial.path("last_run_id").asText());
        Instant firstFire = calendar.now().truncatedTo(ChronoUnit.MINUTES).minus(12, ChronoUnit.MINUTES);
        Instant laterFire = firstFire.plus(5, ChronoUnit.MINUTES);
        setNextFire(scheduleId, firstFire);
        assertThat(calendar.dueIds(calendar.now(), null, 50)).contains(scheduleId);
        assertThat(calendar.dueIds(calendar.now(), scheduleId, 50)).doesNotContain(scheduleId);
        var firstTick = tick();
        assertThat(calendar.pendingFire(scheduleId)).isEqualTo(firstFire);

        assertThat(registry.beginDrain(firstWorker.identity())).isTrue();
        var secondWorker = register("calendar-1");
        setNextFire(scheduleId, laterFire);
        replay(firstTick);
        assertThat(nextFire(scheduleId)).isEqualTo(laterFire);
        tick();
        assertThat(calendar.pendingFire(scheduleId)).isEqualTo(firstFire);
        Instant cursor = nextFire(scheduleId);
        assertThat(cursor).isAfter(laterFire);
        finish(blockingRun);

        var manual = trigger(token, scheduleId, "second-manual");
        UUID manualRun = UUID.fromString(manual.path("last_run_id").asText());
        assertThat(manualRun).isNotEqualTo(blockingRun);
        assertThat(calendar.pendingFire(scheduleId)).isEqualTo(firstFire);
        assertThat(nextFire(scheduleId)).isEqualTo(cursor);
        finish(manualRun);
        replay(firstTick);
        assertThat(calendar.pendingFire(scheduleId)).isEqualTo(firstFire);
        doAnswer(call -> {
            UUID runId = call.getArgument(1);
            assertThat(committed.queryForObject("SELECT worker_id FROM runs WHERE id=?", String.class, runId))
                    .isEqualTo(secondWorker.identity().workerId());
            assertThat(committed.queryForObject("""
                    SELECT count(*) FROM idempotency_keys WHERE scope=? AND idempotency_key=? AND completed_at IS NOT NULL
                    """, Integer.class, "run_schedule_cron:" + scheduleId, firstFire.toString())).isOne();
            return new SchedulerDeliveryAttempt.Result(SchedulerDeliveryAttempt.Outcome.ACCEPTED, 204, null);
        }).when(schedulerTransport).wake(any(), any(), any());
        var cronTick = tick();
        assertThat(calendar.pendingFire(scheduleId)).isNull();
        assertThat(calendar.dueIds(calendar.now(), null, 50)).doesNotContain(scheduleId);
        replay(cronTick);

        var cronRuns = jdbcTemplate.queryForList("""
                SELECT id FROM runs WHERE schedule_id = ? AND scheduled_for = ?
                """, UUID.class, scheduleId, LocalDateTime.ofInstant(firstFire, ZoneOffset.UTC));
        assertThat(cronRuns).hasSize(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE schedule_id = ?", Integer.class, scheduleId))
                .isEqualTo(3);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT response_status FROM idempotency_keys WHERE scope = ? AND idempotency_key = ?
                """, Integer.class, "run_schedule_cron:" + scheduleId, firstFire.toString())).isEqualTo(200);
        verify(schedulerTransport, times(1)).wake(eq(cronTick.invocationId()), eq(cronRuns.getFirst()),
                eq(SchedulerTarget.worker(secondWorker.identity().workerId(), secondWorker.identity().incarnationId())));
        assertThat(journal.countDeliveries(cronTick.invocationId(), SchedulerDeliveryAttempt.Action.WAKE)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM run_workers WHERE schedule_leader", Integer.class)).isZero();
        assertThat(queue.findDueOwned(secondWorker.identity().workerId(), null, 50))
                .extracting(RunWorkerQueueRepository.DueRun::runId).contains(cronRuns.getFirst());
        verify(wakeup, times(1)).wake(manualRun);

        // A completed calendar receipt may expire independently of the durable calendar cursor.
        jdbcTemplate.update("UPDATE idempotency_keys SET completed_at=now() - interval '25 hours' WHERE scope=?",
                "run_schedule_cron:" + scheduleId);
        var prune = SchedulerTaskData.create(SchedulerJobName.SYSTEM_DATA_PRUNE, null, Instant.now());
        journal.createOrRead(prune);
        assertThat(executor.execute(prune.invocationId(), SchedulerTarget.global()).result().summary().processed()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM idempotency_keys WHERE scope=?", Integer.class,
                "run_schedule_cron:" + scheduleId)).isZero();
        replay(cronTick);
        tick();
        assertThat(calendar.pendingFire(scheduleId)).isNull();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE schedule_id = ?", Integer.class, scheduleId))
                .isEqualTo(3);

        mockMvc.perform(post("/api/run-schedules/{id}/pause", scheduleId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        assertThat(trigger(token, scheduleId, "second-manual")).isEqualTo(manual);
        verify(wakeup, times(1)).wake(manualRun);
    }

    @AfterEach
    void drainTestWorkers() {
        jdbcTemplate.update("UPDATE run_workers SET state = 'DRAINING' WHERE worker_id LIKE 'calendar-%'");
    }

    private SchedulerTaskData tick() {
        var task = SchedulerTaskData.create(SchedulerJobName.RUN_SCHEDULE_DISPATCH, null, Instant.now());
        journal.createOrRead(task);
        replay(task);
        return task;
    }

    private void replay(SchedulerTaskData task) {
        assertThat(executor.execute(task.invocationId(), SchedulerTarget.global()).state())
                .isEqualTo(SchedulerExecutionState.SUCCEEDED);
    }

    private WorkerRegistrationSession register(String workerId) {
        var session = new WorkerRegistrationSession(workerId, URI.create("http://127.0.0.1:1"),
                tempDir.resolve(workerId).toString(), "calendar-test", registry, () -> 2, () -> true, () -> true);
        session.registerStarting();
        long revision = jdbcTemplate.queryForObject("""
                SELECT setting_value::bigint FROM system_settings WHERE setting_key = '_internal.settings_revision'
                """, Long.class);
        assertThat(session.acknowledgeSettings(revision, 2)).isTrue();
        assertThat(session.publishReady(revision, identity -> true)).isTrue();
        return session;
    }

    private UUID createSchedule(String token, UUID project, String flow) throws Exception {
        var body = objectMapper.writeValueAsString(Map.of("project_id", project, "flow_canonical_name", flow,
                "target_branch", "main", "feature_request", "calendar test", "publish_mode", "local",
                "ai_session_mode", "isolated_attempt_sessions", "gate_mode", "require_all_gates",
                "cron_expr", "0 0 * * * *", "timezone", "UTC", "overlap_strategy", "queue_one"));
        var result = mockMvc.perform(post("/api/run-schedules").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(objectMapper.readTree(result).path("data").path("id").asText());
    }

    private JsonNode trigger(String token, UUID scheduleId, String key) throws Exception {
        var result = mockMvc.perform(post("/api/run-schedules/{id}/trigger", scheduleId)
                        .header("Authorization", "Bearer " + token).header("Idempotency-Key", key))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(result).path("data");
    }

    private void setNextFire(UUID scheduleId, Instant value) {
        jdbcTemplate.update("UPDATE run_schedules SET next_fire_at = ? WHERE id = ?", LocalDateTime.ofInstant(value, ZoneOffset.UTC), scheduleId);
    }

    private Instant nextFire(UUID scheduleId) {
        return jdbcTemplate.queryForObject("SELECT next_fire_at FROM run_schedules WHERE id = ?",
                LocalDateTime.class, scheduleId).toInstant(ZoneOffset.UTC);
    }

    private void finish(UUID runId) {
        jdbcTemplate.update("UPDATE runs SET status = 'COMPLETED' WHERE id = ?", runId);
    }
}
