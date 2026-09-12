package ru.hgd.sdlc.application.benchmark.port.result;

import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteConfig;

import java.util.List;
import java.util.UUID;

/** Деталь сюита: сводочная строка + кандидаты/задачи/клетки. */
public record SuiteDetailsView(
        SuiteSummaryView summary,
        List<BenchSuiteConfig.Variant> variants,
        List<SuiteTaskView> tasks,
        List<CellView> cells
) {
    /** tags/diff добираются из индекса задач (config-снимок их не хранит); diff — lowercase. */
    public record SuiteTaskView(UUID id, String taskKey, String title, List<String> tags, String diff) {}

    /** agg = среднее известных score из judgeOut (округление 0.1); judge_failed → null. */
    public record CellView(
            UUID id,
            UUID taskId,
            String variantKey,
            int attempt,
            String status,
            String errorCode,
            String note,
            UUID runId,
            List<JudgeOutRecord> judgeOut,
            boolean needsHuman,
            Double agg,
            int nUnknown,
            MetricsView metrics,
            JudgeView judge
    ) {}

    /** Токены/время — только информация, в агрегат не входят; null, пока клетка не финализирована. */
    public record MetricsView(Long tokIn, Long tokOut, Long tokCached, Long durationMs) {}

    public record JudgeView(String flow, UUID runId, boolean cacheHit, boolean failed, Long tokens) {}
}
