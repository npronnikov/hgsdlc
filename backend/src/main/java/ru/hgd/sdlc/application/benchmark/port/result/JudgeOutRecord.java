package ru.hgd.sdlc.application.benchmark.port.result;

/**
 * Запись динамического вердикта судьи (judge-out.json / judgeOut клетки / кэш судьи):
 * key — имя метрики по-русски, score 0–5|null (null = нет данных), reason ∈ {no_etalon, run_not_finalized}.
 * Override человеком: human=true, author=«human:&lt;login&gt;», needsHuman=false.
 */
public record JudgeOutRecord(
        String key,
        Double score,
        String comment,
        String reason,
        Boolean needsHuman,
        Boolean human,
        String author
) {}
