package ru.hgd.sdlc.runtime;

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
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunScheduleState;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.RunScheduleService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.bootstrap.CalendarWorkerFixture;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.net.URI;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles({"test", "test-v2"})
@AutoConfigureMockMvc
@DirtiesContext
@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.application.role=api",
        "hgsdlc.scheduler.legacy-timers=true",
        "hgsdlc.worker.execution-profile-key=calendar-test"
})
class RunScheduleLeadershipPostgresTest extends RuntimeIntegrationTestBase {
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
    @Autowired PlatformTransactionManager transactions;
    @Autowired SystemSettingStore settings;
    @Autowired RunScheduleService schedules;
    @Autowired OwnedRunScheduleState calendar;
    @Autowired RunWorkerQueueRepository queue;
    @MockBean(name = "apiRunWakeAdapter") RunWorkerAdapter wakeup;

    @Test
    void successorRetainsEarliestOccurrenceAndManualReceiptSurvivesPause() throws Exception {
        assertThat(context.getBeansOfType(RunScheduleDispatchJob.class)).isEmpty();
        String repo = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("api-workspace"), repo);
        var project = createProject(repo);
        var flow = createPublishedFlow("calendar-pg", publicationGateFlowYaml("calendar-pg"), "review");
        var firstWorker = register("calendar-0");
        var secondWorker = register("calendar-1");
        var first = new WorkerScheduleLeadership(firstWorker, registry, settings::findSetting, transactions);
        var successor = new WorkerScheduleLeadership(secondWorker, registry, settings::findSetting, transactions);
        assertThat(first.elect()).isTrue();
        assertThat(successor.elect()).isFalse();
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
        schedules.dispatchOwnedDueSchedule(scheduleId, first);
        assertThat(calendar.pendingFire(scheduleId)).isEqualTo(firstFire);

        assertThat(registry.beginDrain(firstWorker.identity())).isTrue();
        assertThat(successor.elect()).isTrue();
        setNextFire(scheduleId, laterFire);
        schedules.dispatchOwnedDueSchedule(scheduleId, first);
        assertThat(nextFire(scheduleId)).isEqualTo(laterFire);
        schedules.dispatchOwnedDueSchedule(scheduleId, successor);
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
        schedules.dispatchOwnedDueSchedule(scheduleId, first);
        assertThat(calendar.pendingFire(scheduleId)).isEqualTo(firstFire);
        schedules.dispatchOwnedDueSchedule(scheduleId, successor);
        assertThat(calendar.pendingFire(scheduleId)).isNull();
        assertThat(calendar.dueIds(calendar.now(), null, 50)).doesNotContain(scheduleId);
        schedules.dispatchOwnedDueSchedule(scheduleId, successor);

        var cronRuns = jdbcTemplate.queryForList("""
                SELECT id FROM runs WHERE schedule_id = ? AND scheduled_for = ?
                """, UUID.class, scheduleId, LocalDateTime.ofInstant(firstFire, ZoneOffset.UTC));
        assertThat(cronRuns).hasSize(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE schedule_id = ?", Integer.class, scheduleId))
                .isEqualTo(3);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT response_status FROM idempotency_keys WHERE scope = ? AND idempotency_key = ?
                """, Integer.class, "run_schedule_cron:" + scheduleId, firstFire.toString())).isEqualTo(200);
        verify(wakeup, times(1)).wake(cronRuns.getFirst());
        assertThat(queue.findDueOwned(secondWorker.identity().workerId(), null, 50))
                .extracting(RunWorkerQueueRepository.DueRun::runId).contains(cronRuns.getFirst());
        verify(wakeup, times(1)).wake(manualRun);

        mockMvc.perform(post("/api/run-schedules/{id}/pause", scheduleId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        assertThat(trigger(token, scheduleId, "second-manual")).isEqualTo(manual);
        verify(wakeup, times(1)).wake(manualRun);
    }

    @AfterEach
    void drainTestWorkers() {
        jdbcTemplate.update("UPDATE run_workers SET state = 'DRAINING', schedule_leader = false WHERE worker_id LIKE 'calendar-%'");
    }

    @Test
    void registeredTimerContinuesThePendingWindowOnTheSuccessor() throws Exception {
        var repo = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("timer-api-workspace"), repo);
        var project = createProject(repo);
        var flow = createPublishedFlow("calendar-timer", publicationGateFlowYaml("calendar-timer"), "review");
        var token = loginFresh("admin", "admin");
        var scheduleId = createSchedule(token, project.getId(), flow.getCanonicalName());
        var firstRoot = Files.createDirectory(tempDir.resolve("timer-first"));
        var secondRoot = Files.createDirectory(tempDir.resolve("timer-successor"));
        try (var first = CalendarWorkerFixture.start(POSTGRES, firstRoot, "calendar-timer-a", 18091);
             var second = CalendarWorkerFixture.start(POSTGRES, secondRoot, "calendar-timer-b", 18092)) {
            var firstWorker = first.getBean(WorkerRegistrationSession.class);
            var successor = second.getBean(WorkerRegistrationSession.class);
            assertThat(firstWorker.acceptsWork()).isTrue();
            assertThat(successor.acceptsWork()).isTrue();
            for (var worker : List.of(first, second)) {
                assertThat(worker.getBean(JobRegistry.class).registrations())
                        .extracting(registration -> registration.job().name()).doesNotContain("workspace-cleanup-queue");
                assertThat(worker.getBean(JobRegistry.class).registrations())
                        .filteredOn(registration -> registration.job().name().equals("run-schedule-dispatch"))
                        .singleElement().satisfies(registration ->
                                assertThat(registration.effectiveSchedule().get()).isEqualTo("PT0.05S / initial delay PT0S"));
            }
            var firstLeader = first.getBean(WorkerScheduleLeadership.class);
            var successorLeader = second.getBean(WorkerScheduleLeadership.class);
            await().atMost(Duration.ofSeconds(10)).until(firstLeader::isCurrentLeader);
            assertThat(successorLeader.isCurrentLeader()).isFalse();

            var blockingRun = UUID.fromString(trigger(token, scheduleId, "timer-blocker").path("last_run_id").asText());
            var firstFire = calendar.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(10);
            setNextFire(scheduleId, firstFire);
            await().atMost(Duration.ofSeconds(10)).until(() -> firstFire.equals(calendar.pendingFire(scheduleId)));

            assertThat(registry.beginDrain(firstWorker.identity())).isTrue();
            await().atMost(Duration.ofSeconds(10)).until(successorLeader::isCurrentLeader);
            finish(blockingRun);
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                assertThat(calendar.pendingFire(scheduleId)).isNull();
                assertThat(jdbcTemplate.queryForList("""
                        SELECT scheduled_for FROM runs WHERE schedule_id = ? AND id <> ?
                        """, LocalDateTime.class, scheduleId, blockingRun))
                        .containsExactly(LocalDateTime.ofInstant(firstFire, ZoneOffset.UTC));
            });
            await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                    assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE schedule_id = ?", Integer.class,
                            scheduleId)).isEqualTo(2));
        }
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
