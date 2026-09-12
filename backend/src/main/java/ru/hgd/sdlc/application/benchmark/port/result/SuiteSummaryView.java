package ru.hgd.sdlc.application.benchmark.port.result;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Строка реестра экспериментов. byCand/avgByCand/nReady индексированы по ordinal кандидата;
 * verdict null, пока итог не готов. Статус — строкой, т.к. EVALUATING производный
 * (suite RUNNING && есть клетки EVALUATING).
 */
public record SuiteSummaryView(
        UUID id,
        String name,
        String status,
        int variantsCount,
        int tasksCount,
        int doneCount,
        int okCount,
        int totalCells,
        List<Double> byCand,
        List<Double> avgByCand,
        List<Integer> nReady,
        VerdictView verdict,
        String projectName,
        String gates,
        String judgeFlow,
        String author,
        Instant createdAt
) {
    /** kind — win | tie | none; wins — «W/M»; glyphOrdinal — победивший кандидат (для глифа/цвета). */
    public record VerdictView(
            String kind,
            Integer glyphOrdinal,
            Double margin,
            String wins,
            Integer ties,
            Double delta
    ) {}
}
