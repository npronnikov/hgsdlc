package ru.hgd.sdlc.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.mock.env.MockEnvironment;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;
import ru.hgd.sdlc.application.scheduling.SchedulerTimingDefaults;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class SchedulerJobCatalogTest {
    @ParameterizedTest
    @CsvSource({
            "run-schedule-dispatch,runtime.scheduler.run-schedules.dispatch-interval-ms,30,10",
            "pr-queue,runtime.pr-queue.interval-ms,30,20",
            "catalog-pr-queue,runtime.pr-queue.interval-ms,30,20",
            "benchmark-dispatch,benchmark.dispatch-interval-ms,60,15",
            "benchmark-evidence,benchmark.evidence-interval-ms,30,18",
            "benchmark-judge,benchmark.judge-interval-ms,30,22",
            "benchmark-report,benchmark.judge-interval-ms,30,22",
            "notification-delivery,hgsdlc.notifications.delivery-interval,10,0",
            "scheduler-worker-sync,hgsdlc.scheduler.worker-sync-interval,10,0",
            "scheduler-history-prune,hgsdlc.scheduler.history-prune-interval,3600,60"
    })
    void usesCurrentRecurringPropertiesAndFixedFirstDelays(String id, String property, long interval, long initial) {
        var environment = new MockEnvironment();
        var catalog = new SchedulerJobCatalog(environment, new SchedulerTimingDefaults(Duration.ofSeconds(30)));
        var now = Instant.parse("2026-03-28T15:00:00Z");
        var definition = catalog.get(SchedulerJobName.of(id));
        assertThat(definition.firstDue(now)).isEqualTo(now.plusSeconds(initial));
        assertThat(definition.nextDue(now)).isEqualTo(now.plusSeconds(interval));
        environment.setProperty(property, "1234");
        assertThat(definition.nextDue(now)).isEqualTo(now.plusMillis(1234));
        assertThat(definition.firstDue(now)).isEqualTo(now.plusSeconds(initial));
    }

    @Test void usesDeploymentEnvironmentOverridesForRecurringPeriods() {
        var environment = new MockEnvironment();
        environment.getPropertySources().addFirst(new SystemEnvironmentPropertySource("deployment", Map.of(
                "BENCHMARK_JUDGE_INTERVAL_MS", "23000", "HGSDLC_SCHEDULER_HISTORY_PRUNE_INTERVAL", "2h")));
        var catalog = new SchedulerJobCatalog(environment, new SchedulerTimingDefaults(Duration.ofSeconds(30)));
        var now = Instant.parse("2026-03-28T15:00:00Z");
        assertThat(catalog.get(SchedulerJobName.BENCHMARK_JUDGE).nextDue(now)).isEqualTo(now.plusSeconds(23));
        assertThat(catalog.get(SchedulerJobName.BENCHMARK_REPORT).nextDue(now)).isEqualTo(now.plusSeconds(23));
        assertThat(catalog.get(SchedulerJobName.SCHEDULER_HISTORY_PRUNE).nextDue(now)).isEqualTo(now.plus(Duration.ofHours(2)));
    }

    @Test void testFixtureMayOverrideTheInitialDelayExplicitly() {
        var catalog = new SchedulerJobCatalog(new MockEnvironment(), new SchedulerTimingDefaults(Duration.ofSeconds(30)),
                Map.of(SchedulerJobName.RUN_SCHEDULE_DISPATCH, Duration.ZERO));
        var now = Instant.parse("2026-03-28T15:00:00Z");
        assertThat(catalog.get(SchedulerJobName.RUN_SCHEDULE_DISPATCH).firstDue(now)).isEqualTo(now);
        assertThat(catalog.get(SchedulerJobName.RUN_SCHEDULE_DISPATCH).nextDue(now)).isEqualTo(now.plusSeconds(30));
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
    void removedRecurringAliasesAndInitialDelayPropertiesAreIgnored() {
        var environment = new MockEnvironment()
                .withProperty("runtime.schedule.dispatch-interval-ms", "130")
                .withProperty("runtime.schedule.dispatch-initial-delay-ms", "120")
                .withProperty("runtime.pr-state-poll-interval-ms", "130")
                .withProperty("runtime.pr-state-poll-initial-delay-ms", "120")
                .withProperty("runtime.scheduler.run-schedules.dispatch-initial-delay-ms", "120")
                .withProperty("runtime.pr-queue.initial-delay-ms", "120")
                .withProperty("benchmark.dispatch-initial-delay-ms", "120")
                .withProperty("benchmark.evidence-initial-delay-ms", "120")
                .withProperty("benchmark.judge-initial-delay-ms", "120");
        var catalog = new SchedulerJobCatalog(environment, new SchedulerTimingDefaults(Duration.ofSeconds(30)));
        var now = Instant.parse("2026-03-28T15:00:00Z");
        assertThat(catalog.get(SchedulerJobName.RUN_SCHEDULE_DISPATCH).nextDue(now)).isEqualTo(now.plusSeconds(30));
        assertThat(catalog.get(SchedulerJobName.PR_QUEUE).nextDue(now)).isEqualTo(now.plusSeconds(30));
        assertThat(catalog.get(SchedulerJobName.CATALOG_PR_QUEUE).nextDue(now)).isEqualTo(now.plusSeconds(30));
        assertThat(catalog.get(SchedulerJobName.RUN_SCHEDULE_DISPATCH).firstDue(now)).isEqualTo(now.plusSeconds(10));
        assertThat(catalog.get(SchedulerJobName.PR_QUEUE).firstDue(now)).isEqualTo(now.plusSeconds(20));
        assertThat(catalog.get(SchedulerJobName.CATALOG_PR_QUEUE).firstDue(now)).isEqualTo(now.plusSeconds(20));
        assertThat(catalog.get(SchedulerJobName.BENCHMARK_DISPATCH).firstDue(now)).isEqualTo(now.plusSeconds(15));
        assertThat(catalog.get(SchedulerJobName.BENCHMARK_EVIDENCE).firstDue(now)).isEqualTo(now.plusSeconds(18));
        assertThat(catalog.get(SchedulerJobName.BENCHMARK_JUDGE).firstDue(now)).isEqualTo(now.plusSeconds(22));
        assertThat(catalog.get(SchedulerJobName.BENCHMARK_REPORT).firstDue(now)).isEqualTo(now.plusSeconds(22));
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
    void runRetentionUsesCurrentSharedCronAndPausesImpossibleExpression() {
        var cron = new AtomicReference<>("0 0 3 * * *");
        var environment = new MockEnvironment().withProperty("hgsdlc.scheduler.zone", "Europe/Moscow");
        var catalog = new SchedulerJobCatalog(environment, new SchedulerTimingDefaults(Duration.ofSeconds(30)), Map.of(), cron::get);
        var job = catalog.get(SchedulerJobName.RUN_RETENTION_PURGE);
        var now = Instant.parse("2026-12-16T00:00:00Z");
        assertThat(job.name().scope()).isEqualTo(SchedulerJobName.Scope.GLOBAL);
        assertThat(job.firstDue(now)).isEqualTo(now.plus(Duration.ofDays(1)));
        cron.set("0 30 5 * * *");
        assertThat(job.nextDue(now)).isEqualTo(now.plus(Duration.ofMinutes(150)));
        assertThat(job.timing().cron()).isEqualTo(cron.get());
        cron.set("0 0 0 31 2 *");
        assertThat(job.nextDue(now)).isEqualTo(com.github.kagkarlsson.scheduler.task.schedule.Schedule.NEVER);
    }

    @Test
    void versionOneTaskPayloadWithoutAppliedCronRemainsReadable() throws Exception {
        var old = new ObjectMapper().registerModule(new JavaTimeModule()).readValue("""
                {"version":1,"jobName":"run-schedule-dispatch","instanceId":"global",
                 "invocationId":"7e9009a6-c60a-4ac7-a2d7-39c860c17dfb","scheduledFor":"2026-12-16T00:00:00Z"}
                """, SchedulerTaskData.class);
        assertThat(old.job()).isEqualTo(SchedulerJobName.RUN_SCHEDULE_DISPATCH);
        assertThat(old.scheduledFor()).isEqualTo(Instant.parse("2026-12-16T00:00:00Z"));
        assertThat(old.appliedCron()).isNull();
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
