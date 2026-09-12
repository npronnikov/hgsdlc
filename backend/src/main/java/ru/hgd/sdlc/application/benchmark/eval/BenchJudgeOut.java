package ru.hgd.sdlc.application.benchmark.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import ru.hgd.sdlc.application.benchmark.port.result.JudgeOutRecord;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteConfig;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Контракт вердикта судьи (judge-out.json / judgeOut клетки / кэш): динамический набор
 * метрик, key — имя по-русски, score 0–5|null, reason ∈ {no_etalon, run_not_finalized}
 * (judge_failed судьёй НЕ пишется — это платформенный флаг провала).
 */
public final class BenchJudgeOut {

    public static final String ARTIFACT_PATH = "judge-out.json";
    public static final Set<String> ALLOWED_REASONS = Set.of("no_etalon", "run_not_finalized");

    private static final ObjectMapper JSON = new ObjectMapper()
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);

    private BenchJudgeOut() {
    }

    public static List<JudgeOutRecord> parse(JsonNode node) {
        if (node == null || !node.isArray() || node.isEmpty()) {
            throw new ValidationException("judge-out.json must be a non-empty array");
        }
        List<JudgeOutRecord> records = new ArrayList<>();
        Set<String> seenKeys = new java.util.HashSet<>();
        for (JsonNode item : node) {
            if (item == null || !item.isObject()) {
                throw new ValidationException("judge-out.json entries must be objects");
            }
            String key = textOrNull(item, "key");
            if (key == null || key.isBlank()) {
                throw new ValidationException("judge-out.json entry has empty key");
            }
            // дубль ключа от LLM дважды учитывался бы в agg, а override перезаписывал лишь первое — считаем провалом судьи
            if (!seenKeys.add(key)) {
                throw new ValidationException("judge-out.json has duplicate key: " + key);
            }
            Double score = scoreOrNull(item, "score");
            String reason = textOrNull(item, "reason");
            if (reason != null && !ALLOWED_REASONS.contains(reason)) {
                throw new ValidationException("judge-out.json entry has invalid reason: " + reason);
            }
            records.add(new JudgeOutRecord(
                    key,
                    score,
                    textOrNull(item, "comment"),
                    reason,
                    firstBool(item, "needs_human", "needsHuman"),
                    boolOrNull(item, "human"),
                    textOrNull(item, "author")));
        }
        return records;
    }

    public static List<JudgeOutRecord> parseJson(String json) {
        if (json == null || json.isBlank()) {
            throw new ValidationException("judge-out.json is empty");
        }
        try {
            return parse(JSON.readTree(json));
        } catch (ValidationException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ValidationException("judge-out.json is unreadable: " + ex.getMessage());
        }
    }

    public static String toJson(List<JudgeOutRecord> records) {
        try {
            return JSON.writeValueAsString(records == null ? List.of() : records);
        } catch (Exception ex) {
            throw new IllegalStateException("judge-out json write failed", ex);
        }
    }

    /** Контракт метрик: множества key вердикта и контракта равны точно, иначе провал судьи. */
    public static void enforceContract(
            List<JudgeOutRecord> verdict, List<BenchSuiteConfig.JudgeMetric> metrics) {
        Set<String> expected = new java.util.LinkedHashSet<>();
        for (BenchSuiteConfig.JudgeMetric metric : metrics) {
            expected.add(metric.key());
        }
        Set<String> actual = new java.util.LinkedHashSet<>();
        for (JudgeOutRecord record : verdict) {
            actual.add(record.key());
        }
        Set<String> missing = new java.util.LinkedHashSet<>(expected);
        missing.removeAll(actual);
        Set<String> extra = new java.util.LinkedHashSet<>(actual);
        extra.removeAll(expected);
        if (!missing.isEmpty() || !extra.isEmpty()) {
            throw new ValidationException(
                    "judge-out.json does not match the metric contract (missing: " + missing
                            + ", extra: " + extra + ")");
        }
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static Boolean boolOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asBoolean();
    }

    private static Boolean firstBool(JsonNode node, String... fields) {
        for (String field : fields) {
            Boolean value = boolOrNull(node, field);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static Double scoreOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isNumber()) {
            throw new ValidationException("judge-out.json score must be a number: " + field);
        }
        double score = value.asDouble();
        if (score < 0 || score > 5) {
            throw new ValidationException("judge-out.json score is out of 0..5: " + score);
        }
        return score;
    }
}
