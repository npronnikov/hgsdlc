package ru.hgd.sdlc.application.benchmark.port.in.command;

import java.util.List;
import java.util.UUID;

/**
 * gates — BenchGatesMode name (AUTO_APPROVE | MANUAL);
 * judgeFlow — пин «canonical@version», null → глобальная настройка bench.judge.flow.
 */
public record StartBenchSuiteCommand(
        String name,
        UUID projectId,
        String gates,
        String judgeFlow,
        List<Variant> variants,
        List<UUID> taskIds
) {
    public record Variant(
            String label,
            String flowCanonicalName,
            String flowVersion,
            String model
    ) {}
}
