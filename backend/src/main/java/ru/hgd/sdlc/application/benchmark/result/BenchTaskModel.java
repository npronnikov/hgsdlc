package ru.hgd.sdlc.application.benchmark.result;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Контракт task.yaml (bench-task/1, каталог per-project). Оценочных секций нет:
 * expected.* — вход судье, токены/время — только информация; judge (nullable) —
 * фиксированный контракт метрик судьи, без него судья динамический.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BenchTaskModel(
        String schema,
        String id,
        String title,
        String project,
        @JsonProperty("base_ref") String baseRef,
        List<String> tags,
        String difficulty,
        String instruction,
        List<Attachment> attachments,
        JudgeContract judge
) {

    public BenchTaskModel(
            String schema,
            String id,
            String title,
            String project,
            String baseRef,
            List<String> tags,
            String difficulty,
            String instruction,
            List<Attachment> attachments
    ) {
        this(schema, id, title, project, baseRef, tags, difficulty, instruction, attachments, null);
    }

    public record Attachment(String path) {}

    /** Контракт судьи: вердикт обязан выставить ровно ключи metrics. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record JudgeContract(List<JudgeMetric> metrics) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record JudgeMetric(String key, String what) {}
}
