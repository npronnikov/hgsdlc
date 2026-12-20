package ru.hgd.sdlc.runtime;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.TestSchedulerJobSelectionConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunScheduleState;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.scheduling.ScheduledRunWake;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.scheduling.SchedulerWorkerDelivery;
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
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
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
        "hgsdlc.worker.execution-profile-key=calendar-scheduler-test",
        "hgsdlc.scheduler.enabled=true",
        "test.scheduler.jobs=run-schedule-dispatch",
        "hgsdlc.scheduler.polling-interval=100ms",
        "runtime.scheduler.run-schedules.dispatch-interval-ms=200",
        "test.scheduler.calendar-initial-delay=0ms"
})
class RunScheduleSchedulerPostgresTest extends RuntimeIntegrationTestBase {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        WorkerSchemaTestDatabase.migrate(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired ApplicationContext context;
    @Autowired WorkerRegistryRepository registry;
    @Autowired OwnedRunScheduleState calendar;
    @Autowired SchedulerInvocationJournal journal;
    @Autowired SchedulerInvocationExecutor executor;
    @MockBean SchedulerWorkerDelivery workerDelivery;
    @MockBean ScheduledRunWake wake;
    @MockBean(name = "apiRunWakeAdapter") RunWorkerAdapter manualWake;

    @AfterEach
    void drainTestWorkers() {
        jdbcTemplate.update("UPDATE run_workers SET state='DRAINING' WHERE worker_id LIKE 'calendar-scheduler-%'");
    }

    @Test
    void controlPlaneKeepsDueWindowUntilReadyWorkerAndReplaysTerminalInvocation() throws Exception {
        assertThat(context.getBeansOfType(RunScheduleDispatchJob.class)).hasSize(1);
        assertThat(context.containsBean("workerScheduleLeadership")).isFalse();
        assertThat(context.getBean(JobRegistry.class).registrations()).noneMatch(registration ->
                registration.job().name().equals("run-schedule-dispatch"));
        String repo = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("api-workspace"), repo);
        var project = createProject(repo);
        var flow = createPublishedFlow("scheduler-calendar-pg", publicationGateFlowYaml("scheduler-calendar-pg"), "review");
        var token = loginFresh("admin", "admin");
        UUID scheduleId = createCalendarSchedule(token, project.getId(), flow.getCanonicalName());
        Instant due = calendar.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(10);
        jdbcTemplate.update("UPDATE run_schedules SET next_fire_at = ? WHERE id = ?", LocalDateTime.ofInstant(due, ZoneOffset.UTC), scheduleId);

        // The engine executes persisted invocations even before a READY destination appears.
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM scheduler_job_executions WHERE job_name='run-schedule-dispatch'
                      AND state='SUCCEEDED' AND result_summary IS NOT NULL
                    """, Integer.class)).isPositive();
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE schedule_id=?", Integer.class, scheduleId)).isZero();
            assertThat(calendar.dueIds(calendar.now(), null, 50)).contains(scheduleId);
        });
        // A retained QUEUE_ONE occurrence is equally durable when no compatible Worker is READY.
        Instant nextFire = calendar.now().plusSeconds(3600).truncatedTo(ChronoUnit.SECONDS);
        jdbcTemplate.update("""
                UPDATE run_schedules SET pending_fire_at=?,queue_one_pending=true,next_fire_at=? WHERE id=?
                """, due.atOffset(ZoneOffset.UTC), LocalDateTime.ofInstant(nextFire, ZoneOffset.UTC), scheduleId);
        var waiting = jdbcTemplate.queryForMap("""
                SELECT next_fire_at,pending_fire_at,queue_one_pending,resource_version,last_run_id,last_launch_error_code
                FROM run_schedules WHERE id=?
                """, scheduleId);
        int ticksBefore = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM scheduler_job_executions WHERE job_name='run-schedule-dispatch' AND state='SUCCEEDED'
                """, Integer.class);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM scheduler_job_executions WHERE job_name='run-schedule-dispatch' AND state='SUCCEEDED'
                    """, Integer.class)).isGreaterThan(ticksBefore);
            assertThat(jdbcTemplate.queryForMap("""
                    SELECT next_fire_at,pending_fire_at,queue_one_pending,resource_version,last_run_id,last_launch_error_code
                    FROM run_schedules WHERE id=?
                    """, scheduleId)).isEqualTo(waiting);
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE schedule_id=?", Integer.class, scheduleId)).isZero();
        });
        registerWorker("calendar-scheduler-0");
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM runs WHERE schedule_id=? AND scheduled_for=?", Integer.class, scheduleId,
                LocalDateTime.ofInstant(due, ZoneOffset.UTC))).isEqualTo(1));
        UUID runId = jdbcTemplate.queryForObject("SELECT id FROM runs WHERE schedule_id=?", UUID.class, scheduleId);
        assertThat(calendar.pendingFire(scheduleId)).isNull();
        verify(wake, times(1)).wakeAfterCommit(any(), eq(runId));
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM run_workers WHERE schedule_leader", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM idempotency_keys WHERE scope=? AND idempotency_key=? AND completed_at IS NOT NULL",
                Integer.class, "run_schedule_cron:" + scheduleId, due.toString())).isEqualTo(1);
        var manualInvocation = SchedulerTaskData.create(SchedulerJobName.RUN_SCHEDULE_DISPATCH, null, Instant.now());
        journal.createOrRead(manualInvocation);
        var terminal = executor.execute(manualInvocation.invocationId(), SchedulerTarget.global());
        assertThat(terminal.state().terminal()).isTrue();
        assertThat(executor.execute(manualInvocation.invocationId(), SchedulerTarget.global())).isEqualTo(terminal);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE schedule_id=?", Integer.class, scheduleId)).isEqualTo(1);
    }
    @Test
    void registeredSchedulerContinuesThePendingWindowOnTheReadySuccessor() throws Exception {
        String repo = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("timer-api-workspace"), repo);
        var project = createProject(repo);
        var flow = createPublishedFlow("scheduler-timer-pending", publicationGateFlowYaml("scheduler-timer-pending"), "review");
        var token = loginFresh("admin", "admin");
        UUID scheduleId = createCalendarSchedule(token, project.getId(), flow.getCanonicalName());
        var firstWorker = registerWorker("calendar-scheduler-timer-a");
        var trigger = mockMvc.perform(post("/api/run-schedules/{scheduleId}/trigger", scheduleId)
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        UUID blockingRun = UUID.fromString(objectMapper.readTree(trigger).path("data").path("last_run_id").asText());
        assertThat(jdbcTemplate.queryForObject("SELECT worker_id FROM runs WHERE id=?", String.class, blockingRun))
                .isEqualTo(firstWorker.identity().workerId());
        Instant firstFire = calendar.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(10);
        jdbcTemplate.update("UPDATE run_schedules SET next_fire_at=? WHERE id=?", LocalDateTime.ofInstant(firstFire, ZoneOffset.UTC), scheduleId);
        await().atMost(Duration.ofSeconds(10)).until(() -> firstFire.equals(calendar.pendingFire(scheduleId)));

        assertThat(registry.beginDrain(firstWorker.identity())).isTrue();
        var successor = registerWorker("calendar-scheduler-timer-b");
        jdbcTemplate.update("UPDATE runs SET status='COMPLETED' WHERE id=?", blockingRun);
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            assertThat(calendar.pendingFire(scheduleId)).isNull();
            assertThat(jdbcTemplate.queryForList("""
                    SELECT scheduled_for FROM runs WHERE schedule_id=? AND id<>?
                    """, LocalDateTime.class, scheduleId, blockingRun))
                    .containsExactly(LocalDateTime.ofInstant(firstFire, ZoneOffset.UTC));
        });
        UUID cronRun = jdbcTemplate.queryForObject("SELECT id FROM runs WHERE schedule_id=? AND id<>?", UUID.class, scheduleId, blockingRun);
        assertThat(jdbcTemplate.queryForObject("SELECT worker_id FROM runs WHERE id=?", String.class, cronRun))
                .isEqualTo(successor.identity().workerId());
        verify(wake, times(1)).wakeAfterCommit(any(), eq(cronRun));
        await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE schedule_id=?", Integer.class, scheduleId)).isEqualTo(2));
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM run_workers WHERE schedule_leader", Integer.class)).isZero();
    }

    private WorkerRegistrationSession registerWorker(String id) {
        var session = new WorkerRegistrationSession(id, URI.create("http://127.0.0.1:1"),
                tempDir.resolve(id).toString(), "calendar-scheduler-test", registry, () -> 2, () -> true, () -> true);
        session.registerStarting();
        Long revision = jdbcTemplate.queryForObject("SELECT setting_value::bigint FROM system_settings WHERE setting_key='_internal.settings_revision'", Long.class);
        assertThat(session.acknowledgeSettings(revision, 2)).isTrue();
        assertThat(session.publishReady(revision, identity -> true)).isTrue();
        return session;
    }

    private UUID createCalendarSchedule(String token, UUID project, String flowName) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("project_id", project, "flow_canonical_name", flowName,
                "target_branch", "main", "feature_request", "scheduler calendar", "publish_mode", "local",
                "ai_session_mode", "isolated_attempt_sessions", "gate_mode", "require_all_gates",
                "cron_expr", "0 0 * * * *", "timezone", "UTC", "overlap_strategy", "queue_one"));
        var result = mockMvc.perform(post("/api/run-schedules").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(objectMapper.readTree(result).path("data").path("id").asText());
    }

}
