package ru.hgd.sdlc.benchmark.judge;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.benchmark.eval.BenchJudgeOut;
import ru.hgd.sdlc.application.benchmark.port.result.JudgeOutRecord;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteConfig;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteService;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;

class BenchJudgeOutTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void parsesDynamicVerdictWithRussianKeys() throws Exception {
        List<JudgeOutRecord> records = BenchJudgeOut.parse(JSON.readTree("""
                [
                  {"key": "соответствие заданию", "score": 4.5, "comment": "почти эталон"},
                  {"key": "тесты", "score": null, "reason": "no_etalon"},
                  {"key": "качество кода", "score": 5}
                ]
                """));

        Assertions.assertEquals(3, records.size());
        Assertions.assertEquals("соответствие заданию", records.get(0).key());
        Assertions.assertEquals(4.5, records.get(0).score());
        Assertions.assertNull(records.get(1).score());
        Assertions.assertEquals("no_etalon", records.get(1).reason());
        Assertions.assertNull(records.get(2).comment());
    }

    @Test
    void rejectsNonArray() {
        Assertions.assertThrows(ValidationException.class,
                () -> BenchJudgeOut.parseJson("{\"key\": \"x\", \"score\": 3}"));
    }

    @Test
    void rejectsEmptyArray() {
        Assertions.assertThrows(ValidationException.class, () -> BenchJudgeOut.parseJson("[]"));
    }

    @Test
    void rejectsBlankKey() {
        Assertions.assertThrows(ValidationException.class,
                () -> BenchJudgeOut.parseJson("[{\"key\": \"  \", \"score\": 3}]"));
    }

    @Test
    void rejectsScoreOutOfRange() {
        Assertions.assertThrows(ValidationException.class,
                () -> BenchJudgeOut.parseJson("[{\"key\": \"ось\", \"score\": 5.5}]"));
        Assertions.assertThrows(ValidationException.class,
                () -> BenchJudgeOut.parseJson("[{\"key\": \"ось\", \"score\": -0.5}]"));
    }

    @Test
    void rejectsUnknownReasonIncludingJudgeFailed() {
        Assertions.assertThrows(ValidationException.class,
                () -> BenchJudgeOut.parseJson("[{\"key\": \"ось\", \"score\": null, \"reason\": \"judge_failed\"}]"));
        Assertions.assertThrows(ValidationException.class,
                () -> BenchJudgeOut.parseJson("[{\"key\": \"ось\", \"score\": null, \"reason\": \"oops\"}]"));
    }

    @Test
    void rejectsUnreadableJson() {
        Assertions.assertThrows(ValidationException.class, () -> BenchJudgeOut.parseJson("{broken"));
    }

    @Test
    void roundTripsThroughJson() {
        List<JudgeOutRecord> records = List.of(new JudgeOutRecord(
                "соответствие заданию", 4.0, "комментарий", null, true, false, null));
        List<JudgeOutRecord> parsed = BenchJudgeOut.parseJson(BenchJudgeOut.toJson(records));
        Assertions.assertEquals(records, parsed);
    }

    @Test
    void artifactAcceptsBothNeedsHumanSpellings() {
        List<JudgeOutRecord> snake = BenchJudgeOut.parseJson(
                "[{\"key\": \"ось\", \"score\": null, \"needs_human\": true}]");
        List<JudgeOutRecord> camel = BenchJudgeOut.parseJson(
                "[{\"key\": \"ось\", \"score\": null, \"needsHuman\": true}]");
        Assertions.assertEquals(Boolean.TRUE, snake.getFirst().needsHuman());
        Assertions.assertEquals(Boolean.TRUE, camel.getFirst().needsHuman());
    }

    /** Судья пишет snake_case, REST читает через parseJudgeOut — needsHuman обязан доезжать до DTO. */
    @Test
    void storedJudgeOutRoundTripsIntoDtoReaderWithNeedsHuman() {
        List<JudgeOutRecord> verdict = List.of(new JudgeOutRecord(
                "Безопасность", null, "нужен человек", "no_etalon", true, null, null));
        String stored = BenchJudgeOut.toJson(verdict);
        Assertions.assertTrue(stored.contains("\"needs_human\""), stored);
        List<JudgeOutRecord> parsed = BenchSuiteService.parseJudgeOut(stored);
        Assertions.assertEquals(verdict, parsed);
        Assertions.assertTrue(BenchSuiteService.needsHuman(parsed));
    }

    // ── контракт метрик ───────────────────────────────────────────────────────

    private static List<BenchSuiteConfig.JudgeMetric> contract(String... keys) {
        return java.util.Arrays.stream(keys)
                .map(key -> new BenchSuiteConfig.JudgeMetric(key, "описание"))
                .toList();
    }

    @Test
    void enforceContractAcceptsExactKeySet() {
        List<JudgeOutRecord> verdict = List.of(
                new JudgeOutRecord("Тесты", 5.0, null, null, null, null, null),
                new JudgeOutRecord("Стиль", null, null, "no_etalon", null, null, null));
        Assertions.assertDoesNotThrow(() ->
                BenchJudgeOut.enforceContract(verdict, contract("Тесты", "Стиль")));
    }

    @Test
    void enforceContractRejectsMissingAndExtraKeys() {
        List<JudgeOutRecord> verdict = List.of(
                new JudgeOutRecord("Стиль", 4.0, null, null, null, null, null),
                new JudgeOutRecord("Лишняя", 3.0, null, null, null, null, null));
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> BenchJudgeOut.enforceContract(verdict, contract("Тесты", "Стиль")));
        Assertions.assertTrue(ex.getMessage().contains("missing: [Тесты]"), ex.getMessage());
        Assertions.assertTrue(ex.getMessage().contains("extra: [Лишняя]"), ex.getMessage());
    }
}
