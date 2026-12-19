package ru.hgd.sdlc.scheduler;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerTimingDefaults;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class SchedulerJobCatalogTest {
    @Test void preservesLegacySettingsAndUsesLatestFixedDelayAfterCompletion() {
        var environment = new MockEnvironment().withProperty("runtime.pr-state-poll-interval-ms", "12000");
        var catalog = new SchedulerJobCatalog(environment, new SchedulerTimingDefaults(Duration.ofSeconds(30)));
        var now = Instant.parse("2026-03-28T15:00:00Z");
        var queue = catalog.get(SchedulerJobName.PR_QUEUE);
        assertThat(queue.firstDue(now)).isEqualTo(now.plusSeconds(20));
        assertThat(queue.nextDue(now)).isEqualTo(now.plusSeconds(12));
        environment.setProperty("runtime.pr-queue.interval-ms", "5000");
        assertThat(queue.nextDue(now)).isEqualTo(now.plusSeconds(5));
        assertThat(catalog.get(SchedulerJobName.BENCHMARK_REPORT).firstDue(now)).isEqualTo(now.plusSeconds(22));
    }

    @ParameterizedTest
    @ValueSource(ints = {30, 47})
    void usesTheExternalGateOwnersDeclaredPollInterval(int seconds) {
        var catalog = new SchedulerJobCatalog(new MockEnvironment(), new SchedulerTimingDefaults(Duration.ofSeconds(seconds)));
        var now = Instant.parse("2026-03-28T15:00:00Z");
        var poll = catalog.get(SchedulerJobName.WORKER_EXTERNAL_GATE_POLL);
        assertThat(poll.firstDue(now)).isEqualTo(now);
        assertThat(poll.nextDue(now)).isEqualTo(now.plusSeconds(seconds));
    }

    @Test void cronUsesConfiguredZoneAndCoalescesMissedSystemWindows() {
        var environment = new MockEnvironment().withProperty("hgsdlc.scheduler.zone", "Europe/Berlin");
        var catalog = new SchedulerJobCatalog(environment, new SchedulerTimingDefaults(Duration.ofSeconds(30)));
        var after = Instant.parse("2026-03-28T15:00:00Z");
        assertThat(catalog.get(SchedulerJobName.WORKER_METRIC_PRUNE).nextDue(after))
                .isEqualTo(Instant.parse("2026-03-29T02:00:00Z"));
        assertThat(catalog.get(SchedulerJobName.ASSISTANT_CHAT_EXPIRY).nextDue(after))
                .isEqualTo(Instant.parse("2026-03-28T15:11:00Z"));
    }

    @Test
    void calendarDelayUsesLegacyKeysOnlyWhenPrimaryKeysAreAbsent() {
        var environment = new MockEnvironment();
        var catalog = new SchedulerJobCatalog(environment, new SchedulerTimingDefaults(Duration.ofSeconds(30)));
        var definition = catalog.get(SchedulerJobName.RUN_SCHEDULE_DISPATCH);
        var now = Instant.parse("2026-03-28T15:00:00Z");
        assertThat(definition.nextDue(now)).isEqualTo(now.plusSeconds(30));
        assertThat(definition.firstDue(now)).isEqualTo(now.plusSeconds(10));
        environment.setProperty("runtime.schedule.dispatch-interval-ms", "130");
        environment.setProperty("runtime.schedule.dispatch-initial-delay-ms", "120");
        assertThat(definition.nextDue(now)).isEqualTo(now.plusMillis(130));
        assertThat(definition.firstDue(now)).isEqualTo(now.plusMillis(120));
        environment.setProperty("runtime.scheduler.run-schedules.dispatch-interval-ms", "50");
        environment.setProperty("runtime.scheduler.run-schedules.dispatch-initial-delay-ms", "20");
        assertThat(definition.nextDue(now)).isEqualTo(now.plusMillis(50));
        assertThat(definition.firstDue(now)).isEqualTo(now.plusMillis(20));
    }

    @Test
    void evidenceAndJudgeBothDefaultToThirtySeconds() {
        var catalog = new SchedulerJobCatalog(new MockEnvironment(), new SchedulerTimingDefaults(Duration.ofSeconds(30)));
        var completed = Instant.parse("2026-12-16T00:00:00Z");
        assertThat(catalog.get(SchedulerJobName.BENCHMARK_EVIDENCE).nextDue(completed))
                .isEqualTo(completed.plusSeconds(30));
        assertThat(catalog.get(SchedulerJobName.BENCHMARK_JUDGE).nextDue(completed))
                .isEqualTo(completed.plusSeconds(30));
    }

    @Test
    void workerMetricPruneFiresDailyAtFourInTheSchedulerZone() {
        var environment = new MockEnvironment().withProperty("hgsdlc.scheduler.zone", "Europe/Moscow");
        var catalog = new SchedulerJobCatalog(environment, new SchedulerTimingDefaults(Duration.ofSeconds(30)));
        var job = catalog.get(SchedulerJobName.WORKER_METRIC_PRUNE);
        var first = job.firstDue(Instant.parse("2026-12-16T00:00:00Z"));
        assertThat(first).isEqualTo(Instant.parse("2026-12-16T01:00:00Z"));
        assertThat(job.nextDue(first.plusMillis(100))).isEqualTo(Instant.parse("2026-12-17T01:00:00Z"));
    }

    @Test
    void idempotencyPruneRunsHourlyWithGlobalScope() {
        var environment = new MockEnvironment().withProperty("hgsdlc.scheduler.zone", "UTC");
        var catalog = new SchedulerJobCatalog(environment, new SchedulerTimingDefaults(Duration.ofSeconds(30)));
        var job = catalog.get(SchedulerJobName.IDEMPOTENCY_PRUNE);
        assertThat(job.name().scope()).isEqualTo(SchedulerJobName.Scope.GLOBAL);
        var first = job.firstDue(Instant.parse("2026-12-19T07:15:00Z"));
        assertThat(first).isEqualTo(Instant.parse("2026-12-19T08:00:00Z"));
        assertThat(job.nextDue(first.plusSeconds(5))).isEqualTo(Instant.parse("2026-12-19T09:00:00Z"));
    }

    @Test
    void chatExpiryFiresEveryHourInTheSchedulerZone() {
        var environment = new MockEnvironment().withProperty("hgsdlc.scheduler.zone", "Europe/Moscow");
        var catalog = new SchedulerJobCatalog(environment, new SchedulerTimingDefaults(Duration.ofSeconds(30)));
        var job = catalog.get(SchedulerJobName.ASSISTANT_CHAT_EXPIRY);
        var first = job.firstDue(Instant.parse("2026-12-15T07:00:00Z"));
        assertThat(first).isEqualTo(Instant.parse("2026-12-15T07:11:00Z"));
        assertThat(job.nextDue(first.plusMillis(100))).isEqualTo(Instant.parse("2026-12-15T08:11:00Z"));
    }
}
