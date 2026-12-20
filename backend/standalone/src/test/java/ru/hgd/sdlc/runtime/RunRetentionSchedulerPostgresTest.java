package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.port.in.RunPurgeUseCase;
import ru.hgd.sdlc.application.webhook.port.in.WebhookUseCase;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.bootstrap.TestSchedulerJobSelectionConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@ActiveProfiles("test")
@SpringBootTest(classes = ApiApplication.class, properties = {
        "hgsdlc.application.role=api", "hgsdlc.scheduler.enabled=true",
        "test.scheduler.jobs=run-retention-purge", "hgsdlc.worker.execution-profile-key=retention-scheduler-test"
})
@Import(TestSchedulerJobSelectionConfiguration.class)
class RunRetentionSchedulerPostgresTest {
    @Container static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");
    private static final Instant WINDOW = Instant.parse("2026-02-01T03:00:00Z");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        WorkerSchemaTestDatabase.migrate(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired RunPurgeUseCase purge;
    @Autowired WebhookUseCase webhooks;
    @Autowired SchedulerInvocationJournal journal;
    @Autowired SchedulerInvocationExecutor receiver;
    @Autowired SystemSettingStore settings;
    @TempDir Path temp;
    private final UUID projectId = UUID.randomUUID();

    @BeforeEach
    void insertProject() {
        jdbc.execute("TRUNCATE runs, workspace_cleanup_jobs, run_purge_audit CASCADE");
        var teamId = UUID.randomUUID();
        var providerId = UUID.randomUUID();
        jdbc.update("INSERT INTO teams(id,name,status,created_at,updated_at) VALUES (?,?,'ACTIVE',now(),now())",
                teamId, "Retention team " + teamId);
        jdbc.update("INSERT INTO scm_providers(id,name,scm_provider,created_at,updated_at) VALUES (?,?,'GITHUB',now(),now())",
                providerId, "Retention SCM " + providerId);
        jdbc.update("""
                INSERT INTO projects(id,name,status,team_id,scm_provider_id,created_at,updated_at)
                VALUES (?,?,'ACTIVE',?,?,now(),now())
                """, projectId, "Retention project " + projectId, teamId, providerId);
    }

    @Test
    void resumedInvocationUsesOriginalWindowAndCurrentRetentionAndCountsAllCommittedBatches() throws Exception {
        var firstOwner = temp.resolve("first-owner");
        var offlineOwner = temp.resolve("offline-owner");
        var firstWorker = insertWorker(firstOwner, "READY");
        var secondWorker = insertWorker(offlineOwner, "UNREACHABLE");
        UUID first = insertRun(firstWorker, firstOwner, 10);
        UUID hook = webhooks.createOutbound(projectId, "retention-hook", "Retention hook",
                "https://example.test/hook", "POST", "RUN_COMPLETED", null, null).id();
        UUID firstDelivery = pausedDelivery(first, hook);
        settings.updateWorkspaceRetentionDaysTerminal(3, "operator");
        var task = SchedulerTaskData.create(SchedulerJobName.RUN_RETENTION_PURGE, null, WINDOW, "0 0 3 * * *");
        var global = SchedulerTarget.global();
        journal.createOrRead(task);
        var lease = journal.claim(task.invocationId(), global, Duration.ofSeconds(2)).lease();
        // Simulate process loss after a committed batch but before the scheduler journal is completed.
        var firstResult = purge.purgeExpired(WINDOW.minus(Duration.ofDays(3)), task.invocationId(), new RunPurgeUseCase.TransactionRunner() {
            @Override public <T> T transaction(Supplier<T> operation) { return journal.inFence(lease, operation); }
        });
        assertThat(firstResult.processed()).isOne();
        assertThat(runExists(first)).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification_deliveries WHERE id=?", Integer.class, firstDelivery)).isZero();
        assertThat(webhooks.resumeOutbound(projectId, hook)).isZero();

        UUID second = insertRun(secondWorker, offlineOwner, 12);
        UUID nowProtectedByRetention = insertRun(firstWorker, firstOwner, 4);
        UUID secondDelivery = pausedDelivery(second, hook);
        UUID retainedDelivery = pausedDelivery(nowProtectedByRetention, hook);
        settings.updateWorkspaceRetentionDaysTerminal(7, "operator");
        await().atMost(Duration.ofSeconds(5)).until(() -> !journal.hasActiveLease(task.invocationId()));
        var completed = receiver.execute(task.invocationId(), global);
        assertThat(completed.attemptGeneration()).isEqualTo(2);
        assertThat(completed.task().scheduledFor()).isEqualTo(WINDOW);
        assertThat(completed.result()).isEqualTo(SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(2, 0, 0, 0)));
        assertThat(runExists(second)).isFalse();
        assertThat(runExists(nowProtectedByRetention)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification_deliveries WHERE id=?", Integer.class, secondDelivery)).isZero();
        assertThat(webhooks.resumeOutbound(projectId, hook)).isOne();
        assertThat(jdbc.queryForObject("SELECT pause_reason FROM notification_deliveries WHERE id=?", String.class, retainedDelivery)).isNull();
        assertThat(jdbc.queryForList("SELECT worker_id FROM workspace_cleanup_jobs ORDER BY worker_id", String.class))
                .containsExactlyInAnyOrder(firstWorker, secondWorker);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run_purge_audit WHERE scheduler_invocation_id=? AND actor='system'",
                Integer.class, task.invocationId())).isEqualTo(2);
        assertThat(firstOwner.resolve("runs").resolve(first.toString()).resolve(".hgsdlc")).exists();
        assertThat(offlineOwner.resolve("runs").resolve(second.toString()).resolve(".hgsdlc")).exists();
        assertThat(receiver.execute(task.invocationId(), global).result()).isEqualTo(completed.result());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run_purge_audit WHERE scheduler_invocation_id=?",
                Integer.class, task.invocationId())).isEqualTo(2);
    }

    private UUID pausedDelivery(UUID run, UUID hook) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO notification_deliveries(id,run_id,hook_id,event,payload_json,created_at,next_attempt_at,
                    attempt_count,pause_reason,paused_at)
                VALUES (?,?,?,'RUN_COMPLETED','{}',now(),now(),1,'SECRET_UNAVAILABLE',now())
                """, id, run, hook);
        return id;
    }

    private boolean runExists(UUID runId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM runs WHERE id=?)", Boolean.class, runId));
    }

    private String insertWorker(Path root, String state) {
        String workerId = "retention-scheduler-" + UUID.randomUUID();
        jdbc.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,capacity,
                    workspace_root,execution_profile_key)
                VALUES (?,?,'http://worker.invalid',?,now(),0,?,'local')
                """, workerId, UUID.randomUUID(), state, root.toString());
        return workerId;
    }

    private UUID insertRun(String worker, Path ownerRoot, int ageDays) throws Exception {
        UUID id = UUID.randomUUID();
        Path workspace = Files.createDirectories(ownerRoot.resolve("runs").resolve(id.toString()));
        Files.createDirectory(workspace.resolve(".hgsdlc"));
        jdbc.update("""
                INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                    current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,
                    workspace_root,worker_id)
                VALUES (?,?,'main','test@1','{}','COMPLETED','done','test','actor',?,?,'REQUIRE_ALL_GATES','RUN_CONSOLE',?,?)
                """, id, projectId, Timestamp.from(WINDOW.minus(Duration.ofDays(ageDays))), "retention-" + id, workspace.toString(), worker);
        return id;
    }
}
