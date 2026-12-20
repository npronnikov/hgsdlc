package ru.hgd.sdlc.scheduler;

import com.zaxxer.hikari.HikariDataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.env.MockEnvironment;
import ru.hgd.sdlc.adapters.persistence.scheduling.JdbcSchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.*;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Map;
import java.util.Set;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;

abstract class SchedulerJournalContracts {
    HikariDataSource datasource;
    JdbcTemplate jdbc;
    JdbcSchedulerInvocationJournal journal;
    SchedulerWorkerAdmission workerAdmission;
    static final SchedulerTarget GLOBAL = SchedulerTarget.global();
    static final SchedulerJobResult SUCCESS = SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(1, 1, 0, 0));

    abstract HikariDataSource datasource();

    @BeforeEach void setup() throws Exception {
        datasource = datasource();
        jdbc = new JdbcTemplate(datasource);
        jdbc.execute("DROP TABLE IF EXISTS scheduler_delivery_attempts");
        jdbc.execute("DROP TABLE IF EXISTS scheduler_job_executions");
        jdbc.execute("DROP TABLE IF EXISTS scheduled_tasks");
        jdbc.execute("DROP TABLE IF EXISTS databasechangelog");
        jdbc.execute("DROP TABLE IF EXISTS databasechangeloglock");
        jdbc.execute("DROP TABLE IF EXISTS business_effects");
        jdbc.execute("DROP TABLE IF EXISTS run_workers");
        jdbc.execute("CREATE TABLE run_workers (schedule_leader boolean NOT NULL)");
        jdbc.execute("INSERT INTO run_workers VALUES (TRUE)");
        SpringLiquibase liquibase = new SpringLiquibase();
        liquibase.setDataSource(datasource);
        liquibase.setChangeLog("classpath:db/changelog/153-scheduler-journal.sql");
        liquibase.afterPropertiesSet();
        assertThat(jdbc.queryForObject("SELECT schedule_leader FROM run_workers", Boolean.class)).isFalse();
        jdbc.execute("CREATE TABLE business_effects (id uuid primary key)");
        workerAdmission = mock(SchedulerWorkerAdmission.class);
        when(workerAdmission.lockReady(anyString(), any(UUID.class))).thenReturn(true);
        journal = new JdbcSchedulerInvocationJournal(jdbc, new DataSourceTransactionManager(datasource), workerAdmission);
    }

    @AfterEach void cleanup() {
        datasource.close();
    }

    SchedulerTaskData task() {
        return SchedulerTaskData.create(SchedulerJobName.RUN_SCHEDULE_DISPATCH, null, Instant.now());
    }

    @Test void dynamicRetentionReconcilesUnclaimedWindowsAndPreservesAcceptedInvocation() throws Exception {
        var cron = new AtomicReference<>("0 0 3 * * *");
        var now = Instant.parse("2026-12-16T00:00:00Z");
        var job = SchedulerJobName.RUN_RETENTION_PURGE;
        var catalog = new SchedulerJobCatalog(new MockEnvironment().withProperty("hgsdlc.scheduler.zone", "UTC"),
                new SchedulerTimingDefaults(Duration.ofSeconds(30)), Map.of(), cron::get);
        SchedulerEngine first = new SchedulerEngine(datasource, journal, catalog, mock(SchedulerJobProcessor.class),
                Clock.fixed(now, ZoneOffset.UTC), Set.of(job), SchedulerEngine.Configuration.defaults());
        SchedulerEngine second = new SchedulerEngine(datasource, journal, catalog, mock(SchedulerJobProcessor.class),
                Clock.fixed(now, ZoneOffset.UTC), Set.of(job), SchedulerEngine.Configuration.defaults());
        first.reconcileRetentionCron();
        var original = first.schedules(job).getFirst();
        assertThat(original.nextExecution()).isEqualTo(now.plus(Duration.ofHours(3)));
        cron.set("0 30 5 * * *");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(first::reconcileRetentionCron);
            var b = pool.submit(second::reconcileRetentionCron);
            a.get(5, TimeUnit.SECONDS);
            b.get(5, TimeUnit.SECONDS);
        }
        var changed = first.schedules(job).getFirst();
        assertThat(changed.task().invocationId()).isNotEqualTo(original.task().invocationId());
        assertThat(changed.task().appliedCron()).isEqualTo(cron.get());
        assertThat(changed.nextExecution()).isEqualTo(changed.task().scheduledFor())
                .isEqualTo(now.plus(Duration.ofMinutes(330)));
        assertThat(jdbc.queryForObject("SELECT execution_time FROM scheduled_tasks WHERE task_name=?", Timestamp.class, job.id()).toInstant())
                .isEqualTo(changed.nextExecution());
        second.reconcileRetentionCron();
        assertThat(second.schedules(job).getFirst().task()).isEqualTo(changed.task());
        assertThat(journal.find(original.task().invocationId())).isEmpty();

        cron.set("0 0 0 31 2 *");
        first.reconcileRetentionCron();
        assertThat(first.schedules(job).getFirst().paused()).isTrue();
        var directory = mock(SchedulerWorkerDirectory.class);
        when(directory.workers()).thenReturn(List.of());
        var paused = new SchedulerDiagnostics(second, catalog, journal, directory, jdbc, Clock.fixed(now, ZoneOffset.UTC))
                .snapshot().entries().getFirst();
        assertThat(paused.status()).isEqualTo(SchedulerDiagnosticsQuery.Status.FAILED);
        assertThat(paused.nextExecution()).isNull();

        cron.set("0 0 4 * * *");
        second.reconcileRetentionCron();
        var resumed = first.schedules(job).getFirst();
        assertThat(resumed.paused()).isFalse();
        assertThat(resumed.nextExecution()).isEqualTo(now.plus(Duration.ofHours(4)));
        journal.createOrRead(resumed.task());
        journal.claim(resumed.task().invocationId(), GLOBAL, Duration.ofMinutes(1));
        cron.set("0 0 6 * * *");
        first.reconcileRetentionCron();
        assertThat(first.schedules(job).getFirst().task()).isEqualTo(resumed.task());
    }

    @Test void retentionAuditUnavailableRetainsTheInvocationForLeaseRecovery() {
        var task = SchedulerTaskData.create(SchedulerJobName.RUN_RETENTION_PURGE, null, Instant.now(), "0 0 3 * * *");
        journal.createOrRead(task);
        var calls = new AtomicInteger();
        ScheduledJobHandler handler = new ScheduledJobHandler() {
            @Override public SchedulerJobName job() { return SchedulerJobName.RUN_RETENTION_PURGE; }
            @Override public SchedulerJobResult execute(Context context) {
                if (calls.incrementAndGet() == 1) {
                    context.transaction(() -> jdbc.update("INSERT INTO business_effects VALUES (?)", task.invocationId()));
                    throw new DataAccessResourceFailureException("simulated audit read failure");
                }
                return SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(
                        jdbc.queryForObject("SELECT count(*) FROM business_effects WHERE id=?", Long.class, task.invocationId()),
                        0, 0, 0));
            }
        };
        try (var receiver = new SchedulerInvocationExecutor(journal, List.of(handler), Duration.ofMillis(600), Duration.ofMillis(100))) {
            assertThatThrownBy(() -> receiver.execute(task.invocationId(), GLOBAL)).isInstanceOf(DataAccessResourceFailureException.class);
            assertThat(journal.find(task.invocationId()).orElseThrow().state()).isEqualTo(SchedulerExecutionState.RUNNING);
            await().atMost(Duration.ofSeconds(4)).until(() -> !journal.hasActiveLease(task.invocationId()));
            var completed = receiver.execute(task.invocationId(), GLOBAL);
            assertThat(completed.attemptGeneration()).isEqualTo(2);
            assertThat(completed.result().summary().processed()).isOne();
        }
    }

    @Test void concurrentCreationAndAdmissionOnlyOneGeneration() throws Exception {
        var task = task();
        var otherJournal = new JdbcSchedulerInvocationJournal(jdbc, new DataSourceTransactionManager(datasource), workerAdmission);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> {
                start.await();
                journal.createOrRead(task);
                return journal.claim(task.invocationId(), GLOBAL, Duration.ofSeconds(30));
            });
            var b = pool.submit(() -> {
                start.await();
                otherJournal.createOrRead(task);
                return otherJournal.claim(task.invocationId(), GLOBAL, Duration.ofSeconds(30));
            });
            start.countDown();
            var claims = List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
            assertThat(claims).filteredOn(SchedulerExecution.Claim::accepted).hasSize(1);
            var lease = claims.stream().filter(SchedulerExecution.Claim::accepted).findFirst().orElseThrow().lease();
            assertThat(lease.generation()).isEqualTo(1);
            assertThat(journal.finishWithoutActiveLease(task.invocationId(), SchedulerJobResult.failed("TIMEOUT")).state())
                    .isEqualTo(SchedulerExecutionState.RUNNING);
            assertThat(journal.complete(lease, SUCCESS).result()).isEqualTo(SUCCESS);
            assertThat(otherJournal.claim(task.invocationId(), GLOBAL, Duration.ofSeconds(30)).execution().result()).isEqualTo(SUCCESS);
            assertThat(otherJournal.complete(lease, SUCCESS).result()).isEqualTo(SUCCESS);
        }
    }

    @Test void expiredGenerationCannotCommitProtectedBusinessChangesOrResult() {
        var task = task();
        journal.createOrRead(task);
        var stale = journal.claim(task.invocationId(), GLOBAL, Duration.ofMillis(120)).lease();
        await().atMost(Duration.ofSeconds(3)).until(() -> !journal.heartbeat(stale, Duration.ofMillis(1)));
        var fresh = journal.claim(task.invocationId(), GLOBAL, Duration.ofSeconds(30)).lease();
        assertThat(fresh.generation()).isEqualTo(2);
        assertThatThrownBy(() -> journal.inFence(stale,
                () -> jdbc.update("INSERT INTO business_effects VALUES (?)", task.invocationId())))
                .isInstanceOf(SchedulerLeaseLostException.class);
        assertThatThrownBy(() -> journal.complete(stale, SUCCESS)).isInstanceOf(SchedulerLeaseLostException.class);
        journal.inFence(fresh, () -> jdbc.update("INSERT INTO business_effects VALUES (?)", task.invocationId()));
        assertThat(journal.complete(fresh, SUCCESS).result()).isEqualTo(SUCCESS);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_effects", Integer.class)).isEqualTo(1);
    }

    @Test void targetBindingStaysImmutableAndHistoryRetainsUnadvancedResults() {
        var task = SchedulerTaskData.create(SchedulerJobName.PR_QUEUE, "worker-one", Instant.now());
        var target = SchedulerTarget.worker("worker-one", UUID.randomUUID());
        journal.createOrRead(task);
        assertThat(journal.bindTarget(task.invocationId(), target).target()).isEqualTo(target);
        var replacement = SchedulerTarget.worker("worker-one", UUID.randomUUID());
        assertThat(journal.bindTarget(task.invocationId(), replacement).target()).isEqualTo(target);
        assertThatThrownBy(() -> journal.claim(task.invocationId(), replacement, Duration.ofSeconds(30)))
                .isInstanceOf(IllegalArgumentException.class);
        var delivery = journal.beginDelivery(task.invocationId(), SchedulerDeliveryAttempt.Action.EXECUTE, target, null);
        journal.completeDelivery(delivery.id(), new SchedulerDeliveryAttempt.Result(SchedulerDeliveryAttempt.Outcome.UNKNOWN,
                null, "DELIVERY_TIMEOUT"));
        var accepted = journal.claim(task.invocationId(), target, Duration.ofSeconds(30)).lease();
        journal.complete(accepted, SUCCESS);
        var pending = task();
        journal.createOrRead(pending);
        assertThat(journal.pruneHistory(Instant.now().plusSeconds(5), 100)).isZero();
        assertThat(journal.deliveries(task.invocationId(), 0, 20)).hasSize(1);
        assertThat(journal.executions(new SchedulerHistoryQueries.Filter(SchedulerJobName.PR_QUEUE, "worker-one",
                SchedulerExecutionState.SUCCEEDED, 0, 20))).hasSize(1);
        assertThat(journal.latestCompletedExecution(task.job(), task.instanceId())).get()
                .extracting(SchedulerExecution::result).isEqualTo(SUCCESS);
        assertThat(journal.latestDelivery(task.invocationId())).get()
                .extracting(SchedulerDeliveryAttempt::outcome).isEqualTo(SchedulerDeliveryAttempt.Outcome.UNKNOWN);
        journal.markAdvanced(task.invocationId());
        assertThat(journal.pruneHistory(Instant.now().plusSeconds(5), 100)).isEqualTo(1);
        assertThat(journal.deliveries(task.invocationId(), 0, 20)).isEmpty();
        assertThat(journal.find(pending.invocationId())).isPresent();
    }

    @Test void historyPruneReadsCurrentRetentionAndKeepsRecentOrUnadvancedExecutions() {
        var old = historyRecord(40, 40);
        var middle = historyRecord(10, 10);
        var fresh = historyRecord(2, 2);
        var unadvanced = historyRecord(40, null);
        var recentlyAdvanced = historyRecord(40, 2);
        var pending = task();
        journal.createOrRead(pending);

        var engine = mock(SchedulerEngine.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<SchedulerEngine> engineProvider = mock(ObjectProvider.class);
        when(engineProvider.getObject()).thenReturn(engine);
        var retention = new AtomicInteger(30);
        var cleanup = new SchedulerRuntimeConfiguration().schedulerHistoryCleanup(journal, retention::get, engineProvider);
        var now = Instant.now();

        assertThat(cleanup.deleteBefore(cleanup.prepareCutoff(now), 1000)).isEqualTo(1);
        assertThat(journal.find(old)).isEmpty();
        assertThat(journal.find(middle)).isPresent();

        retention.set(7);
        assertThat(cleanup.deleteBefore(cleanup.prepareCutoff(now), 1000)).isEqualTo(1);
        assertThat(journal.find(middle)).isEmpty();
        assertThat(journal.find(fresh)).isPresent();
        assertThat(journal.find(unadvanced)).isPresent();
        assertThat(journal.find(recentlyAdvanced)).isPresent();
        assertThat(journal.find(pending.invocationId())).isPresent();
        verify(engine, times(2)).reconcileAdvancementMarkers();
    }

    @Test void historySupportsDailyVolumesOverTenThousandAndRecoversAfterCommittedBatch() {
        var now = Instant.now();
        var old = Timestamp.from(now.minus(Duration.ofDays(10)));
        var cutoff = now.minus(Duration.ofDays(7));
        var entries = new java.util.ArrayList<Object[]>();
        for (int i = 0; i < 10_251; i++) {
            entries.add(new Object[]{UUID.randomUUID(), old, old, old});
        }
        jdbc.batchUpdate("""
                INSERT INTO scheduler_job_executions(invocation_id, job_name, instance_id, scheduled_for,
                    target_kind, state, finished_at, result_code, result_summary, advanced_at)
                VALUES (?, 'scheduler-history-prune', 'global', ?, 'GLOBAL', 'SUCCEEDED',
                        ?, 'OK', '{"processed":2,"created":0,"skipped":0,"failed":0}', ?)
                """, entries);
        var unadvanced = historyRecord(40, null);
        var recentlyAdvanced = historyRecord(40, 2);
        var fresh = historyRecord(2, 2);
        var pending = task();
        journal.createOrRead(pending);
        var running = task();
        journal.createOrRead(running);
        journal.claim(running.invocationId(), GLOBAL, Duration.ofSeconds(30));

        var prune = SchedulerTaskData.create(SchedulerJobName.SYSTEM_DATA_PRUNE, null, now);
        journal.createOrRead(prune);
        var interrupted = journal.claim(prune.invocationId(), GLOBAL, Duration.ofSeconds(20));
        assertThat(journal.<Integer>inFence(interrupted.lease(), () -> journal.pruneHistory(cutoff, 1000))).isEqualTo(1000);
        jdbc.update("UPDATE scheduler_job_executions SET lease_expires_at=? WHERE invocation_id=?",
                Timestamp.from(now.minusSeconds(1)), prune.invocationId());
        var recovered = journal.claim(prune.invocationId(), GLOBAL, Duration.ofSeconds(30)).lease();
        assertThat(recovered.generation()).isEqualTo(2);
        assertThatThrownBy(() -> journal.inFence(interrupted.lease(), () -> journal.pruneHistory(cutoff, 1000)))
                .isInstanceOf(SchedulerLeaseLostException.class);

        int count;
        int deleted = 0;
        do {
            count = journal.inFence(recovered, () -> journal.pruneHistory(cutoff, 1000));
            deleted += count;
        } while (count == 1000);
        assertThat(deleted).isEqualTo(9251);
        assertThat(journal.pruneHistory(cutoff, 1000)).isZero();
        assertThat(journal.executions(new SchedulerHistoryQueries.Filter(SchedulerJobName.SCHEDULER_HISTORY_PRUNE,
                null, null, 0, 20))).isEmpty();
        for (var protectedId : List.of(unadvanced, recentlyAdvanced, fresh, pending.invocationId(), running.invocationId())) {
            assertThat(journal.find(protectedId)).isPresent();
        }
    }

    private UUID historyRecord(int finishedDaysAgo, Integer advancedDaysAgo) {
        var task = task();
        journal.createOrRead(task);
        var lease = journal.claim(task.invocationId(), GLOBAL, Duration.ofSeconds(30)).lease();
        journal.complete(lease, SUCCESS);
        var now = Instant.now();
        jdbc.update("UPDATE scheduler_job_executions SET finished_at=?, advanced_at=? WHERE invocation_id=?",
                Timestamp.from(now.minus(Duration.ofDays(finishedDaysAgo))),
                advancedDaysAgo == null ? null : Timestamp.from(now.minus(Duration.ofDays(advancedDaysAgo))),
                task.invocationId());
        return task.invocationId();
    }

    @Test void staleWorkerRegistrationCannotAcceptOrFenceDomainChanges() {
        var task = SchedulerTaskData.create(SchedulerJobName.PR_QUEUE, "worker-one", Instant.now());
        var target = SchedulerTarget.worker("worker-one", UUID.randomUUID());
        journal.createOrRead(task);
        journal.bindTarget(task.invocationId(), target);
        when(workerAdmission.lockReady(anyString(), any(UUID.class))).thenReturn(false);
        assertThat(journal.claim(task.invocationId(), target, Duration.ofSeconds(30)).accepted()).isFalse();
        when(workerAdmission.lockReady(anyString(), any(UUID.class))).thenReturn(true);
        var lease = journal.claim(task.invocationId(), target, Duration.ofSeconds(30)).lease();
        when(workerAdmission.lockReady(anyString(), any(UUID.class))).thenReturn(false);
        assertThatThrownBy(() -> journal.inFence(lease,
                () -> jdbc.update("INSERT INTO business_effects VALUES (?)", task.invocationId())))
                .isInstanceOf(SchedulerLeaseLostException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_effects", Integer.class)).isZero();
        verify(workerAdmission, times(3)).lockReady(target.workerId(), target.incarnationId());
    }

    @Test void wakeRequiresExactPersistedCalendarBindingAndInterruptedDeliveryIsReconciled() {
        var task = task();
        journal.createOrRead(task);
        var lease = journal.claim(task.invocationId(), GLOBAL, Duration.ofSeconds(30)).lease();
        var target = SchedulerTarget.worker("worker-one", UUID.randomUUID());
        var runId = UUID.randomUUID();
        var wake = journal.beginDelivery(task.invocationId(), SchedulerDeliveryAttempt.Action.WAKE, target, runId);
        assertThat(journal.hasPendingWake(task.invocationId(), runId, target)).isTrue();
        assertThat(journal.hasPendingWake(task.invocationId(), UUID.randomUUID(), target)).isFalse();
        assertThat(journal.hasPendingWake(task.invocationId(), runId, SchedulerTarget.worker("worker-one", UUID.randomUUID()))).isFalse();
        journal.complete(lease, SUCCESS);
        var next = SchedulerTaskData.create(task.job(), null, task.scheduledFor().plusSeconds(30));
        // Simulate persistence of the next task and a crash before the advancement marker.
        journal.markSuperseded(next);
        assertThat(journal.find(task.invocationId()).orElseThrow().advancedAt()).isNotNull();
        assertThat(journal.deliveries(task.invocationId(), 0, 10).getFirst().outcome())
                .isEqualTo(SchedulerDeliveryAttempt.Outcome.UNKNOWN);
        assertThat(journal.hasPendingWake(task.invocationId(), runId, target)).isFalse();
        var late = journal.completeDelivery(wake.id(), new SchedulerDeliveryAttempt.Result(SchedulerDeliveryAttempt.Outcome.ACCEPTED, 202, null));
        assertThat(late.outcome()).isEqualTo(SchedulerDeliveryAttempt.Outcome.ACCEPTED);
    }

    @Test void independentlyRenewedAsyncReceiverAdmissionSurvivesLongHandlerAndRejectsOverCapacity() throws Exception {
        var first = task();
        var second = task();
        journal.createOrRead(first);
        journal.createOrRead(second);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        ScheduledJobHandler handler = new ScheduledJobHandler() {
            @Override public SchedulerJobName job() { return SchedulerJobName.RUN_SCHEDULE_DISPATCH; }
            @Override public SchedulerJobResult execute(Context context) {
                calls.incrementAndGet();
                entered.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("test timed out");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                context.transaction(() -> jdbc.update("INSERT INTO business_effects VALUES (?)", context.task().invocationId()));
                return SUCCESS;
            }
        };
        try (var receiver = new SchedulerInvocationExecutor(journal, List.of(handler), Duration.ofMillis(600), Duration.ofMillis(100), 1)) {
            try {
                assertThat(receiver.accept(first.invocationId(), GLOBAL).state()).isEqualTo(SchedulerExecutionState.RUNNING);
                assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(receiver.accept(second.invocationId(), GLOBAL).state()).isEqualTo(SchedulerExecutionState.PENDING);
                await().atMost(Duration.ofSeconds(4)).until(() -> {
                    var execution = journal.find(first.invocationId()).orElseThrow();
                    return execution.lastHeartbeatAt().isAfter(execution.startedAt().plusMillis(700));
                });
                assertThat(receiver.accept(first.invocationId(), GLOBAL).attemptGeneration()).isEqualTo(1);
            } finally {
                release.countDown();
            }
            await().atMost(Duration.ofSeconds(4)).until(() -> journal.find(first.invocationId()).orElseThrow().state().terminal());
            assertThat(journal.find(first.invocationId()).orElseThrow().result()).isEqualTo(SUCCESS);
            assertThat(receiver.execute(first.invocationId(), GLOBAL).result()).isEqualTo(SUCCESS);
            assertThat(calls).hasValue(1);
        }
    }
}
