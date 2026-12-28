package ru.hgd.sdlc.scheduler;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.LifecycleProcessor;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.scheduling.JdbcSchedulerInvocationJournal;

import javax.sql.DataSource;
import ru.hgd.sdlc.application.scheduling.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

abstract class SchedulerRecoveryContracts extends SchedulerJournalFixture {
    @Test void productionRegistersAllJobsEvenWhenOldOrTestSelectionPropertiesArePresent() {
        // Register actual production beans but do not execute any business jobs in this fixture.
        var runner = new ApplicationContextRunner()
                .withUserConfiguration(SchedulerRuntimeConfiguration.class)
                .withPropertyValues("hgsdlc.scheduler.enabled=true", "hgsdlc.application.role=api",
                        "spring.profiles.active=test", "hgsdlc.scheduler.jobs=run-schedule-dispatch",
                        "HGSDLC_SCHEDULER_JOBS=notification-delivery", "test.scheduler.jobs=idempotency-prune")
                .withBean("lifecycleProcessor", LifecycleProcessor.class, () -> mock(LifecycleProcessor.class))
                .withBean(DataSource.class, () -> datasource, definition -> definition.setDestroyMethodName(""))
                .withBean(JdbcTemplate.class, () -> jdbc)
                .withBean(SchedulerTimingDefaults.class, () -> new SchedulerTimingDefaults(Duration.ofSeconds(30)))
                .withBean(JdbcSchedulerInvocationJournal.class, () -> journal)
                .withBean(SchedulerWorkerDirectory.class, () -> mock(SchedulerWorkerDirectory.class))
                .withBean(SchedulerInvocationExecutor.class, () -> mock(SchedulerInvocationExecutor.class))
                .withBean(SchedulerWorkerDelivery.class, () -> mock(SchedulerWorkerDelivery.class))
                .withBean(RunRetentionCronPolicy.class, () -> () -> "0 0 3 * * *")
                .withBean(SchedulerHistoryRetentionPolicy.class, () -> () -> 7);
        for (var name : SchedulerJobName.schedulableJobs()) {
            if (name.scope() == SchedulerJobName.Scope.GLOBAL && name != SchedulerJobName.SCHEDULER_WORKER_SYNC) {
                runner = runner.withBean(name.id(), ScheduledJobHandler.class, () -> {
                    var handler = mock(ScheduledJobHandler.class);
                    when(handler.job()).thenReturn(name);
                    return handler;
                });
            }
        }
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            var catalog = context.getBean(SchedulerJobCatalog.class);
            var engine = context.getBean(SchedulerEngine.class);
            for (var name : SchedulerJobName.schedulableJobs()) {
                if (name.scope() == SchedulerJobName.Scope.GLOBAL) {
                    assertThat(engine.ensureScheduled(SchedulerTaskData.create(name, null,
                            catalog.get(name).firstDue(Instant.now())))).isTrue();
                }
            }
            engine.reconcileWorkers(List.of("ready-worker"));
            assertThat(engine.schedules(null)).extracting(entry -> entry.task().job())
                    .containsExactlyInAnyOrderElementsOf(SchedulerJobName.schedulableJobs());
            assertThat(engine.schedules(null)).filteredOn(entry -> entry.task().job().scope() == SchedulerJobName.Scope.WORKER)
                    .allSatisfy(entry -> assertThat(entry.task().workerId()).isEqualTo("ready-worker"));
            assertThat(engine.schedules(null)).extracting(entry -> entry.task().job())
                    .contains(SchedulerJobName.SCHEDULER_WORKER_SYNC, SchedulerJobName.SYSTEM_DATA_PRUNE,
                            SchedulerJobName.NOTIFICATION_DELIVERY);
        });
    }

    @Test void twoEnginesAdvanceCommittedResultWithoutRepeatingBusinessHandler() {
        var original = task();
        journal.createOrRead(original);
        var lease = journal.claim(original.invocationId(), GLOBAL, Duration.ofSeconds(30)).lease();
        journal.inFence(lease, () -> jdbc.update("INSERT INTO business_effects VALUES (?)", original.invocationId()));
        journal.complete(lease, SUCCESS);
        var calls = new AtomicInteger();
        try (var receiver = receiver(calls)) {
            var a = engine(receiver);
            var b = engine(receiver);
            assertThat(a.ensureScheduled(original)).isTrue();
            assertThat(b.ensureScheduled(task())).isFalse();
            // The first engine begins with an invocation whose journal commit survived a crash.
            a.start();
            b.start();
            try {
                awaitAdvance(a, original);
                assertThat(calls).hasValue(0);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_effects", Integer.class)).isEqualTo(1);
            } finally {
                a.stop();
                b.stop();
            }
            var restarted = engine(receiver);
            restarted.start();
            try {
                var current = restarted.schedules(original.job()).getFirst();
                assertThat(current.task().invocationId()).isNotEqualTo(original.invocationId());
                assertThat(current.task().scheduledFor()).isEqualTo(current.nextExecution());
            } finally {
                restarted.stop();
            }
        }
    }

    @Test void expiredAcceptedInvocationDeliveredExactlyOnceToTwoEngines() {
        var original = task();
        journal.createOrRead(original);
        var dead = journal.claim(original.invocationId(), GLOBAL, Duration.ofMillis(70)).lease();
        // Simulate process loss after journal acceptance and before domain effects.
        await().atMost(Duration.ofSeconds(3)).until(() -> !journal.heartbeat(dead, Duration.ofMillis(1)));
        var calls = new AtomicInteger();
        try (var receiver = receiver(calls)) {
            var a = engine(receiver);
            var b = engine(receiver);
            a.ensureScheduled(original);
            a.start();
            b.start();
            try {
                awaitAdvance(a, original);
                assertThat(calls).hasValue(1);
                assertThat(journal.find(original.invocationId()).orElseThrow().attemptGeneration()).isEqualTo(2);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_effects", Integer.class)).isEqualTo(1);
            } finally {
                a.stop();
                b.stop();
            }
        }
    }

    @Test void retentionCronChangeCancelsUnclaimedWindowAndInvalidCronDoesNotBlockOtherJobs() {
        var cron = new AtomicReference<>("0 0 0 31 2 *");
        var dispatchCalls = new AtomicInteger();
        var retentionCalls = new AtomicInteger();
        ScheduledJobHandler purge = new ScheduledJobHandler() {
            @Override public SchedulerJobName job() { return SchedulerJobName.RUN_RETENTION_PURGE; }
            @Override public SchedulerJobResult execute(Context context) {
                retentionCalls.incrementAndGet();
                return SUCCESS;
            }
        };
        ScheduledJobHandler dispatch = new ScheduledJobHandler() {
            @Override public SchedulerJobName job() { return SchedulerJobName.RUN_SCHEDULE_DISPATCH; }
            @Override public SchedulerJobResult execute(Context context) {
                dispatchCalls.incrementAndGet();
                return SUCCESS;
            }
        };
        var env = new MockEnvironment().withProperty("hgsdlc.scheduler.zone", "UTC")
                .withProperty("runtime.scheduler.run-schedules.dispatch-interval-ms", "60000");
        var catalog = new SchedulerJobCatalog(env, new SchedulerTimingDefaults(Duration.ofSeconds(30)),
                Map.of(SchedulerJobName.RUN_SCHEDULE_DISPATCH, Duration.ZERO), cron::get);
        try (var receiver = new SchedulerInvocationExecutor(journal, List.of(purge, dispatch), Duration.ofSeconds(2), Duration.ofMillis(200))) {
            var processor = new SchedulerJobProcessor(journal, receiver, mock(SchedulerWorkerDelivery.class), 3);
            var config = new SchedulerEngine.Configuration(2, Duration.ofMillis(100), Duration.ofMillis(250), 4,
                    Duration.ofMillis(150), Duration.ofSeconds(2));
            var jobs = Set.of(purge.job(), dispatch.job());
            var first = new SchedulerEngine(datasource, journal, catalog, processor, Clock.systemUTC(), jobs, config);
            var second = new SchedulerEngine(datasource, journal, catalog, processor, Clock.systemUTC(), jobs, config);
            first.start();
            second.start();
            try {
                assertThat(first.schedules(purge.job()).getFirst().paused()).isTrue();
                await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(dispatchCalls).hasValue(1));
                var future = ZonedDateTime.now(ZoneOffset.UTC).plusSeconds(5);
                cron.set("%d %d %d %d %d *".formatted(future.getSecond(), future.getMinute(), future.getHour(),
                        future.getDayOfMonth(), future.getMonthValue()));
                first.reconcileRetentionCron();
                var previous = first.schedules(purge.job()).getFirst();
                assertThat(previous.paused()).isFalse();
                var later = future.plusDays(2);
                cron.set("%d %d %d %d %d *".formatted(later.getSecond(), later.getMinute(), later.getHour(),
                        later.getDayOfMonth(), later.getMonthValue()));
                second.reconcileRetentionCron();
                var changed = first.schedules(purge.job()).getFirst();
                assertThat(changed.task().invocationId()).isNotEqualTo(previous.task().invocationId());
                assertThat(changed.task().appliedCron()).isEqualTo(cron.get());
                var cancelled = previous;
                await().atMost(Duration.ofSeconds(8)).until(() -> Instant.now().isAfter(cancelled.nextExecution().plusMillis(500)));
                assertThat(journal.find(cancelled.task().invocationId())).isEmpty();
                assertThat(retentionCalls).hasValue(0);
                assertThat(first.schedules(purge.job()).getFirst().task()).isEqualTo(changed.task());
            } finally {
                first.stop();
                second.stop();
            }
        }
    }

    @Test void ambiguousRemoteDeliveryReadsDurableSuccessAndDoesNotExecuteAgain() {
        var task = SchedulerTaskData.create(SchedulerJobName.PR_QUEUE, "worker-one", Instant.now());
        var incarnation = UUID.randomUUID();
        var calls = new AtomicInteger();
        SchedulerWorkerDelivery workers = new SchedulerWorkerDelivery() {
            @Override public Optional<UUID> readyIncarnation(String workerId) { return Optional.of(incarnation); }
            @Override public SchedulerDeliveryAttempt.Result execute(SchedulerTaskData requested, SchedulerTarget target) {
                calls.incrementAndGet();
                var lease = journal.claim(requested.invocationId(), target, Duration.ofSeconds(30)).lease();
                journal.complete(lease, SUCCESS);
                throw new IllegalStateException("simulated lost response");
            }
            @Override public SchedulerDeliveryAttempt.Result status(UUID invocation, SchedulerTarget target) {
                throw new AssertionError("completed invocation was polled");
            }
        };
        try (var receiver = new SchedulerInvocationExecutor(journal, List.of(), Duration.ofSeconds(2), Duration.ofMillis(200))) {
            var processor = new SchedulerJobProcessor(journal, receiver, workers, 3);
            assertThat(processor.process(task).result()).isEqualTo(SUCCESS);
            assertThat(processor.process(task).result()).isEqualTo(SUCCESS);
            assertThat(calls).hasValue(1);
            assertThat(journal.deliveries(task.invocationId(), 0, 10)).singleElement()
                    .extracting(SchedulerDeliveryAttempt::outcome).isEqualTo(SchedulerDeliveryAttempt.Outcome.UNKNOWN);
        }
    }

    @Test void unavailableWorkerIsPausedAndResumedWithoutChangingPendingIdentity() {
        SchedulerWorkerDelivery workers = new SchedulerWorkerDelivery() {
            @Override public Optional<UUID> readyIncarnation(String workerId) { return Optional.empty(); }
            @Override public SchedulerDeliveryAttempt.Result execute(SchedulerTaskData task, SchedulerTarget target) {
                throw new AssertionError("Unexpected delivery");
            }
            @Override public SchedulerDeliveryAttempt.Result status(UUID invocation, SchedulerTarget target) {
                throw new AssertionError("Unexpected status");
            }
        };
        try (var receiver = new SchedulerInvocationExecutor(journal, List.of(), Duration.ofSeconds(2), Duration.ofMillis(200))) {
            var processor = new SchedulerJobProcessor(journal, receiver, workers, 3);
            var engine = new SchedulerEngine(datasource, journal, new SchedulerJobCatalog(new MockEnvironment(), new SchedulerTimingDefaults(Duration.ofSeconds(30))),
                    processor, Clock.systemUTC(), Set.of(SchedulerJobName.PR_QUEUE), SchedulerEngine.Configuration.defaults());
            engine.reconcileWorkers(List.of("worker-one"));
            var original = engine.schedules(SchedulerJobName.PR_QUEUE).getFirst();
            assertThat(original.paused()).isFalse();
            engine.reconcileWorkers(List.of());
            var paused = engine.schedules(SchedulerJobName.PR_QUEUE).getFirst();
            assertThat(paused.paused()).isTrue();
            assertThat(paused.task()).isEqualTo(original.task());
            engine.reconcileWorkers(List.of("worker-one"));
            var resumed = engine.schedules(SchedulerJobName.PR_QUEUE).getFirst();
            assertThat(resumed.paused()).isFalse();
            assertThat(resumed.task()).isEqualTo(original.task());
            assertThat(resumed.nextExecution()).isBefore(Instant.now().plusSeconds(1));
        }
    }

    private SchedulerInvocationExecutor receiver(AtomicInteger calls) {
        ScheduledJobHandler handler = new ScheduledJobHandler() {
            @Override public SchedulerJobName job() { return SchedulerJobName.RUN_SCHEDULE_DISPATCH; }
            @Override public SchedulerJobResult execute(Context context) {
                calls.incrementAndGet();
                context.transaction(() -> jdbc.update("INSERT INTO business_effects VALUES (?)", context.task().invocationId()));
                return SUCCESS;
            }
        };
        return new SchedulerInvocationExecutor(journal, List.of(handler), Duration.ofSeconds(2), Duration.ofMillis(200));
    }

    private SchedulerEngine engine(SchedulerInvocationExecutor receiver) {
        var noWorkers = new SchedulerWorkerDelivery() {
            @Override public Optional<UUID> readyIncarnation(String workerId) { return Optional.empty(); }
            @Override public SchedulerDeliveryAttempt.Result execute(SchedulerTaskData task, SchedulerTarget target) {
                throw new AssertionError("Unexpected worker delivery");
            }
            @Override public SchedulerDeliveryAttempt.Result status(UUID invocation, SchedulerTarget target) {
                throw new AssertionError("Unexpected worker delivery status");
            }
        };
        var processor = new SchedulerJobProcessor(journal, receiver, noWorkers, 3);
        var env = new MockEnvironment().withProperty("runtime.scheduler.run-schedules.dispatch-interval-ms", "60000");
        var catalog = new SchedulerJobCatalog(env, new SchedulerTimingDefaults(Duration.ofSeconds(30)));
        var config = new SchedulerEngine.Configuration(2, Duration.ofMillis(100), Duration.ofMillis(250), 4,
                Duration.ofMillis(150), Duration.ofSeconds(2));
        return new SchedulerEngine(datasource, journal, catalog, processor, Clock.systemUTC(),
                Set.of(SchedulerJobName.RUN_SCHEDULE_DISPATCH), config);
    }

    private void awaitAdvance(SchedulerEngine engine, SchedulerTaskData original) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            var schedules = engine.schedules(original.job());
            assertThat(schedules).hasSize(1);
            var schedule = schedules.getFirst();
            assertThat(schedule.task().invocationId()).isNotEqualTo(original.invocationId());
            assertThat(schedule.task().scheduledFor()).isEqualTo(schedule.nextExecution());
            var execution = journal.find(original.invocationId()).orElseThrow();
            assertThat(execution.state()).isEqualTo(SchedulerExecutionState.SUCCEEDED);
            assertThat(execution.result()).isEqualTo(SUCCESS);
            assertThat(execution.advancedAt()).isNotNull();
            // The next run is due one dispatch interval after the completion, in the engine's clock. It is compared with
            // the previous planned time of that same clock: on PostgreSQL the journal stamps finished_at with the database clock.
            assertThat(schedule.nextExecution()).isAfter(original.scheduledFor().plusSeconds(59));
        });
    }
}
