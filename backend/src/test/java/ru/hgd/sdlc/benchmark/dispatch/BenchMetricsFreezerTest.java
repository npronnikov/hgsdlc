package ru.hgd.sdlc.benchmark.dispatch;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.benchmark.suite.BenchMetricsFreezer;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.time.Instant;
import java.util.List;

class BenchMetricsFreezerTest {

    private final BenchMetricsFreezer freezer = new BenchMetricsFreezer();

    @Test
    void freezesTokensFromRunAggregate() {
        RunEntity run = run(Instant.parse("2026-09-11T10:00:00Z"), Instant.parse("2026-09-11T10:02:30Z"));
        run.setTokenUsageJson("""
                {"input_tokens":1000,"output_tokens":200,"cached_input_tokens":50,
                 "cache_read_input_tokens":300,"known":true}
                """);

        BenchMetricsFreezer.FrozenMetrics metrics = freezer.freeze(run, List.of());

        // tokIn = input + cache_read; tokCached = cached_input + cache_read
        Assertions.assertEquals(1300L, metrics.tokIn());
        Assertions.assertEquals(200L, metrics.tokOut());
        Assertions.assertEquals(350L, metrics.tokCached());
        Assertions.assertEquals(150_000L, metrics.durationMs());
    }

    @Test
    void unknownUsageFreezesNullTokensButKeepsDuration() {
        RunEntity run = run(Instant.parse("2026-09-11T10:00:00Z"), Instant.parse("2026-09-11T10:01:00Z"));
        run.setTokenUsageJson("{\"known\":false}");

        BenchMetricsFreezer.FrozenMetrics metrics = freezer.freeze(run, List.of());

        Assertions.assertNull(metrics.tokIn());
        Assertions.assertNull(metrics.tokOut());
        Assertions.assertNull(metrics.tokCached());
        Assertions.assertEquals(60_000L, metrics.durationMs());
    }

    @Test
    void missingRunAggregateFallsBackToNodeSum() {
        RunEntity run = run(Instant.parse("2026-09-11T10:00:00Z"), Instant.parse("2026-09-11T10:00:01Z"));
        run.setTokenUsageJson(null);
        ru.hgd.sdlc.domain.execution.NodeExecutionEntity node =
                new ru.hgd.sdlc.domain.execution.NodeExecutionEntity();
        node.setTokenUsageJson(
                "{\"input_tokens\":10,\"output_tokens\":5,\"cached_input_tokens\":1,"
                        + "\"cache_read_input_tokens\":2,\"known\":true}");

        BenchMetricsFreezer.FrozenMetrics metrics = freezer.freeze(run, List.of(node));

        Assertions.assertEquals(12L, metrics.tokIn());
        Assertions.assertEquals(5L, metrics.tokOut());
        Assertions.assertEquals(3L, metrics.tokCached());
    }

    @Test
    void noTimingYieldsNullDuration() {
        BenchMetricsFreezer.FrozenMetrics metrics = freezer.freeze(new RunEntity(), List.of());
        Assertions.assertNull(metrics.durationMs());
        Assertions.assertNull(metrics.tokIn());
    }

    private static RunEntity run(Instant startedAt, Instant finishedAt) {
        RunEntity run = new RunEntity();
        run.setStartedAt(startedAt);
        run.setFinishedAt(finishedAt);
        return run;
    }
}
