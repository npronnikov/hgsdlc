package ru.hgd.sdlc.application.benchmark.suite;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Замороженный снимок условий эксперимента (config_json, schema bench-suite/2).
 * Пишется при старте сьюта, читается диспетчером/финализатором/судьёй —
 * «ничего не живёт в Java, всё замораживается». Байты вложений задач живут в
 * benchmark_suite_task_attachments; в config_json остаются только имена.
 */
public record BenchSuiteConfig(
        String schema,
        List<Variant> variants,
        Map<String, TaskSnapshot> tasks,
        Judge judge
) {
    public static final String SCHEMA = "bench-suite/2";

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);

    // мета-режим без байтов вложений (legacy-конфиги держали их инлайн, десятки MB):
    // имена остаются, content_base64 пропускается парсером без аллокации строки
    private static final ObjectMapper META_MAPPER = new ObjectMapper()
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .addMixIn(Attachment.class, AttachmentBytesIgnored.class);

    @JsonIgnoreProperties({"content_base64", "contentBase64"})
    private abstract static class AttachmentBytesIgnored {}

    public record TaskSnapshot(
            String taskKey,
            String title,
            String baseRef,
            String baseSha,
            String taskHash,
            String instruction,
            List<Attachment> attachments,
            List<JudgeMetric> metrics
    ) {

        /** Без контракта судьи (динамический режим) — старые config_json читаются с metrics=null. */
        public TaskSnapshot(
                String taskKey,
                String title,
                String baseRef,
                String baseSha,
                String taskHash,
                String instruction,
                List<Attachment> attachments
        ) {
            this(taskKey, title, baseRef, baseSha, taskHash, instruction, attachments, null);
        }
    }

    /** Метрика контракта судьи, замороженная в config_json (task.yaml judge.metrics). */
    public record JudgeMetric(String key, String what) {}

    /** contentBase64=null — мета-вид (config_json); байты гидратируются из таблицы вложений. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Attachment(String name, String contentBase64) {}

    /** Кандидат, замороженный в config_json.variants[]; ключи клеток ссылаются на {@code key}. */
    public record Variant(
            int ordinal,
            String key,
            String label,
            String flowCanonicalName,
            String flowVersion,
            String model
    ) {}

    public record Judge(String flowCanonicalName, String flowVersion, String model) {}

    public static BenchSuiteConfig read(String configJson) {
        if (configJson == null || configJson.isBlank()) {
            return null;
        }
        try {
            return MAPPER.readValue(configJson, BenchSuiteConfig.class);
        } catch (Exception e) {
            throw new IllegalStateException("bench suite config read failed", e);
        }
    }

    public static String write(BenchSuiteConfig config) {
        try {
            return MAPPER.writeValueAsString(config);
        } catch (Exception e) {
            throw new IllegalStateException("bench suite config write failed", e);
        }
    }

    public static BenchSuiteConfig readQuietly(String configJson) {
        try {
            return read(configJson);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Мета-снимок: имена вложений есть, байты (contentBase64) пропущены. */
    public static BenchSuiteConfig readMetaQuietly(String configJson) {
        if (configJson == null || configJson.isBlank()) {
            return null;
        }
        try {
            return META_MAPPER.readValue(configJson, BenchSuiteConfig.class);
        } catch (Exception ex) {
            return null;
        }
    }

    public TaskSnapshot taskOf(UUID taskId) {
        return tasks == null ? null : tasks.get(taskId == null ? null : taskId.toString());
    }

    public Variant variantOf(String variantKey) {
        if (variants == null) {
            return null;
        }
        return variants.stream()
                .filter(variant -> variant.key().equals(variantKey))
                .findFirst()
                .orElse(null);
    }
}
