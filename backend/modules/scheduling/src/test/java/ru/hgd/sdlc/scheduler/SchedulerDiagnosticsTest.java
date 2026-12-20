package ru.hgd.sdlc.scheduler;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import ru.hgd.sdlc.application.scheduling.SchedulerWorkerDirectory;
import ru.hgd.sdlc.application.scheduling.SchedulerDeliveryAttempt;
import ru.hgd.sdlc.application.scheduling.SchedulerExecution;
import ru.hgd.sdlc.application.scheduling.SchedulerExecutionState;
import ru.hgd.sdlc.application.scheduling.SchedulerHistoryQueries;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;
import ru.hgd.sdlc.application.scheduling.SchedulerTimingDefaults;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class SchedulerDiagnosticsTest {
    private static final Instant NOW = Instant.parse("2026-12-18T00:00:00Z");
    private final SchedulerEngine engine = mock(SchedulerEngine.class);
    private final SchedulerHistoryQueries history = mock(SchedulerHistoryQueries.class);
    private final SchedulerWorkerDirectory directory = mock(SchedulerWorkerDirectory.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SchedulerJobCatalog catalog = new SchedulerJobCatalog(new MockEnvironment()
            .withProperty("runtime.pr-queue.interval-ms", "42000").withProperty("hgsdlc.scheduler.zone", "Europe/Moscow"),
            new SchedulerTimingDefaults(Duration.ofSeconds(30)));
    private final SchedulerDiagnostics diagnostics = new SchedulerDiagnostics(engine, catalog, history, directory, jdbc,
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void readsActualTimingLastResultAndDeliveryAndClassifiesOfflineTarget() {
        var worker = "worker-a";
        var incarnation = UUID.randomUUID();
        var route = new SchedulerWorkerDirectory.Worker(worker, incarnation, true);
        var previous = SchedulerTaskData.create(SchedulerJobName.PR_QUEUE, worker, NOW.minusSeconds(30));
        var target = SchedulerTarget.worker(worker, incarnation);
        var completed = new SchedulerExecution(previous, target, SchedulerExecutionState.SUCCEEDED, 1,
                NOW.minusSeconds(29), NOW.minusSeconds(28), null, NOW.minusSeconds(27),
                SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(4, 0, 0, 0)), NOW.minusSeconds(26));
        var delivery = new SchedulerDeliveryAttempt(UUID.randomUUID(), previous.invocationId(), SchedulerDeliveryAttempt.Action.EXECUTE,
                target, null, NOW.minusSeconds(29), NOW.minusSeconds(28), SchedulerDeliveryAttempt.Outcome.ACCEPTED, 202, null);
        var current = SchedulerTaskData.create(SchedulerJobName.PR_QUEUE, worker, NOW.plusSeconds(12));
        var offline = SchedulerTaskData.create(SchedulerJobName.PR_QUEUE, "worker-offline", NOW.minusSeconds(4));
        when(engine.isRunning()).thenReturn(true);
        when(directory.workers()).thenReturn(List.of(route));
        when(engine.schedules(null)).thenReturn(List.of(
                new SchedulerScheduleQueries.Entry(current, current.scheduledFor(), false, false, null,
                        NOW.minusSeconds(27), null, 0, null),
                new SchedulerScheduleQueries.Entry(offline, offline.scheduledFor(), true, false, null,
                        null, null, 0, null)));
        when(history.latestCompletedExecution(previous.job(), previous.instanceId())).thenReturn(Optional.of(completed));
        when(history.latestDelivery(previous.invocationId())).thenReturn(Optional.of(delivery));
        var snapshot = diagnostics.snapshot();
        assertThat(snapshot.running()).isTrue();
        assertThat(snapshot.databaseAvailable()).isTrue();
        assertThat(snapshot.lastSuccessfulReadAt()).isEqualTo(NOW);
        var ready = snapshot.entries().getFirst();
        assertThat(ready.status()).isEqualTo(SchedulerDiagnostics.Status.SCHEDULED);
        assertThat(ready.timing().intervalMillis()).isEqualTo(42_000L);
        assertThat(ready.timing().initialDelayMillis()).isEqualTo(20_000L);
        assertThat(ready.nextExecution()).isEqualTo(current.scheduledFor());
        assertThat(ready.incarnationId()).isEqualTo(incarnation);
        assertThat(ready.lastExecution()).isEqualTo(completed);
        assertThat(ready.latestDelivery().outcome()).isEqualTo(SchedulerDeliveryAttempt.Outcome.ACCEPTED);
        assertThat(snapshot.entries().getLast().status()).isEqualTo(SchedulerDiagnostics.Status.OFFLINE);
        assertThat(snapshot.entries().getLast().nextExecution()).isNull();
        assertThat(catalog.get(SchedulerJobName.ASSISTANT_CHAT_EXPIRY).timing().zone()).isEqualTo("Europe/Moscow");
        when(engine.schedules(null)).thenThrow(new IllegalStateException("private connection metadata"));
        var unavailable = diagnostics.snapshot();
        assertThat(unavailable.databaseAvailable()).isFalse();
        assertThat(unavailable.entries()).isEmpty();
        assertThat(unavailable.lastSuccessfulReadAt()).isEqualTo(NOW);
    }

    @Test
    void runningExecutionWithLiveLeaseAndPastDueTimeAreSeparateFromHistory() {
        var task = SchedulerTaskData.create(SchedulerJobName.RUN_SCHEDULE_DISPATCH, null, NOW.minusSeconds(3));
        var current = new SchedulerExecution(task, SchedulerTarget.global(), SchedulerExecutionState.RUNNING, 2,
                NOW.minusSeconds(2), NOW.minusSeconds(1), NOW.plusSeconds(4), null, null, null);
        when(engine.schedules(null)).thenReturn(List.of(new SchedulerScheduleQueries.Entry(task, task.scheduledFor(),
                false, true, "planner", null, null, 0, current)));
        var row = diagnostics.snapshot().entries().getFirst();
        assertThat(row.status()).isEqualTo(SchedulerDiagnostics.Status.RUNNING);
        assertThat(row.overdueMillis()).isEqualTo(3000);
        assertThat(row.currentExecution()).isEqualTo(current);
        assertThat(row.lastExecution()).isNull();
    }
}
