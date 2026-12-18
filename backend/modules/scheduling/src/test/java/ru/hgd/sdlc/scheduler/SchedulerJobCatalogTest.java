package ru.hgd.sdlc.scheduler;

import org.junit.jupiter.api.Test;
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

    @Test void usesTheExternalGateOwnersDeclaredPollInterval() {
        var catalog = new SchedulerJobCatalog(new MockEnvironment(), new SchedulerTimingDefaults(Duration.ofSeconds(47)));
        var now = Instant.parse("2026-03-28T15:00:00Z");
        var poll = catalog.get(SchedulerJobName.WORKER_EXTERNAL_GATE_POLL);
        assertThat(poll.firstDue(now)).isEqualTo(now);
        assertThat(poll.nextDue(now)).isEqualTo(now.plusSeconds(47));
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
}
