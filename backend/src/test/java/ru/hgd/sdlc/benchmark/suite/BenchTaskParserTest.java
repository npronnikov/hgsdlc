package ru.hgd.sdlc.benchmark.suite;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.benchmark.BenchTaskService;
import ru.hgd.sdlc.application.benchmark.result.BenchTaskModel;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.util.List;

/** Контракт task.yaml (bench-task/1): parse + семантика + нормализация для task_hash. */
class BenchTaskParserTest {

    private final BenchTaskService parser = new BenchTaskService(null, null, null, null, null);

    private static final String VALID = """
            schema: bench-task/1
            id: fix-budget-rounding
            title: Починить округление бюджета
            project: 8f3c2a1e-6b0b-4c9a-9d2e-000000000001
            base_ref: main
            tags: [reports, bug]
            difficulty: easy
            instruction: |
              Починить округление бюджета в суточных отчётах.
              Округлять до копеек.
            attachments:
              - path: spec.md
            expected:
              artifacts:
                - "wallet/report.py"
              checklist:
                - Округление до копеек
              verification:
                - command: python -m pytest -q
                  expect_exit_code: 0
                  timeout_seconds: 300
            source:
              created_by: human
            """;

    @Test
    void parsesValidTaskYaml() {
        BenchTaskModel model = parser.parse(VALID, "fix-budget-rounding");
        Assertions.assertEquals("fix-budget-rounding", model.id());
        Assertions.assertEquals("Починить округление бюджета", model.title());
        Assertions.assertEquals("main", model.baseRef());
        Assertions.assertEquals(List.of("reports", "bug"), model.tags());
        Assertions.assertEquals("easy", model.difficulty());
        Assertions.assertEquals("8f3c2a1e-6b0b-4c9a-9d2e-000000000001", model.project());
        Assertions.assertEquals(1, model.attachments().size());
        Assertions.assertEquals("spec.md", model.attachments().getFirst().path());
    }

    @Test
    void legacyEvalSectionIsIgnored() {
        String yaml = VALID + """
                eval:
                  axes:
                    test_coverage:
                      enabled: false
                """;
        Assertions.assertDoesNotThrow(() -> parser.parse(yaml, "fix-budget-rounding"));
    }

    @Test
    void unknownTopLevelKeyIsRejected() {
        String yaml = VALID.replace("schema: bench-task/1", "schema: bench-task/1\nunexpected_key: 1");
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(yaml, "fix-budget-rounding"));
        Assertions.assertTrue(ex.getMessage().contains("unknown task.yaml key: unexpected_key"),
                ex.getMessage());
    }

    @Test
    void idMustMatchDirectoryName() {
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(VALID, "other-task"));
        Assertions.assertTrue(ex.getMessage().contains("id must match directory name"),
                ex.getMessage());
    }

    @Test
    void invalidIdSlugIsRejected() {
        String yaml = VALID.replace("id: fix-budget-rounding", "id: Fix Budget!");
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(yaml, "Fix Budget!"));
        Assertions.assertTrue(ex.getMessage().contains("id must match"), ex.getMessage());
    }

    @Test
    void missingInstructionIsRejected() {
        String yaml = """
                schema: bench-task/1
                id: fix-budget-rounding
                title: Починить округление бюджета
                base_ref: main
                difficulty: easy
                source:
                  created_by: human
                """;
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(yaml, "fix-budget-rounding"));
        Assertions.assertTrue(ex.getMessage().contains("instruction is required"), ex.getMessage());
    }

    @Test
    void unsupportedDifficultyIsRejected() {
        String yaml = VALID.replace("difficulty: easy", "difficulty: brutal");
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(yaml, "fix-budget-rounding"));
        Assertions.assertTrue(ex.getMessage().contains("difficulty must be one of"), ex.getMessage());
    }

    @Test
    void tooManyTagsIsRejected() {
        String yaml = VALID.replace("tags: [reports, bug]",
                "tags: [a, b, c, d, e, f, g, h, i, j, k, l, m, n, o, p, q]");
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(yaml, "fix-budget-rounding"));
        Assertions.assertTrue(ex.getMessage().contains("too many tags"), ex.getMessage());
    }

    @Test
    void attachmentPathEscapeIsRejected() {
        String yaml = VALID.replace("path: spec.md", "path: ../escape.md");
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(yaml, "fix-budget-rounding"));
        Assertions.assertTrue(ex.getMessage().contains("invalid attachment path"), ex.getMessage());
    }

    @Test
    void unsupportedSchemaVersionIsRejected() {
        String yaml = VALID.replace("bench-task/1", "bench-task/9");
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(yaml, "fix-budget-rounding"));
        Assertions.assertTrue(ex.getMessage().contains("unsupported bench-task schema"), ex.getMessage());
    }

    @Test
    void normalizeIsStableAcrossFormatting() {
        String reformatted = VALID
                .replace("tags: [reports, bug]", "tags:\n  - reports\n  - bug")
                .replace("difficulty: easy", "difficulty:   'easy'")
                .replace("title: Починить округление бюджета", "title: \"Починить округление бюджета\"   ");
        Assertions.assertEquals(
                ChecksumUtil.sha256(parser.normalize(VALID)),
                ChecksumUtil.sha256(parser.normalize(reformatted)));
    }

    // ── контракт судьи (judge.metrics) ───────────────────────────────────────

    private static final String JUDGE_CONTRACT = """
            judge:
              metrics:
                - key: Соответствие заданию
                  what: Все требования инструкции выполнены.
                - key: Тесты
                  what: pytest зелёные, симптом покрыт.
            """;

    @Test
    void parsesJudgeContract() {
        BenchTaskModel model = parser.parse(VALID + JUDGE_CONTRACT, "fix-budget-rounding");
        Assertions.assertEquals(2, model.judge().metrics().size());
        Assertions.assertEquals("Соответствие заданию", model.judge().metrics().getFirst().key());
        Assertions.assertEquals("pytest зелёные, симптом покрыт.", model.judge().metrics().get(1).what());
    }

    /** Нет блока = динамический режим: обратная совместимость дев-стенда. */
    @Test
    void taskWithoutJudgeBlockKeepsDynamicMode() {
        Assertions.assertNull(parser.parse(VALID, "fix-budget-rounding").judge());
    }

    @Test
    void judgeContractChangesTaskHash() {
        Assertions.assertNotEquals(
                ChecksumUtil.sha256(parser.normalize(VALID)),
                ChecksumUtil.sha256(parser.normalize(VALID + JUDGE_CONTRACT)));
    }

    @Test
    void duplicateJudgeMetricKeyIsRejected() {
        String yaml = VALID + """
                judge:
                  metrics:
                    - key: Тесты
                      what: Зелёные.
                    - key: Тесты
                      what: Ещё раз.
                """;
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(yaml, "fix-budget-rounding"));
        Assertions.assertTrue(ex.getMessage().contains("duplicate judge metric key: Тесты"), ex.getMessage());
    }

    @Test
    void blankJudgeMetricWhatIsRejected() {
        String yaml = VALID + """
                judge:
                  metrics:
                    - key: Тесты
                      what: ""
                """;
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(yaml, "fix-budget-rounding"));
        Assertions.assertTrue(ex.getMessage().contains("judge metric what is required"), ex.getMessage());
    }

    @Test
    void missingJudgeMetricKeyIsRejected() {
        String yaml = VALID + """
                judge:
                  metrics:
                    - what: Без ключа.
                """;
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(yaml, "fix-budget-rounding"));
        Assertions.assertTrue(ex.getMessage().contains("judge metric key is required"), ex.getMessage());
    }

    @Test
    void unknownJudgeMetricFieldIsRejected() {
        String yaml = VALID + """
                judge:
                  metrics:
                    - key: Тесты
                      what: Зелёные.
                      weight: 2
                """;
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(yaml, "fix-budget-rounding"));
        Assertions.assertTrue(ex.getMessage().contains("unknown judge metric key: weight"), ex.getMessage());
    }

    @Test
    void unknownJudgeSectionKeyIsRejected() {
        String yaml = VALID + """
                judge:
                  scale: 10
                  metrics:
                    - key: Тесты
                      what: Зелёные.
                """;
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(yaml, "fix-budget-rounding"));
        Assertions.assertTrue(ex.getMessage().contains("unknown judge key: scale"), ex.getMessage());
    }

    @Test
    void judgeWithoutMetricsIsRejected() {
        String yaml = VALID + "judge: {}\n";
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(yaml, "fix-budget-rounding"));
        Assertions.assertTrue(ex.getMessage().contains("judge.metrics is required"), ex.getMessage());
    }

    @Test
    void emptyJudgeMetricsListIsRejected() {
        String yaml = VALID + "judge:\n  metrics: []\n";
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(yaml, "fix-budget-rounding"));
        Assertions.assertTrue(ex.getMessage().contains("at least one metric"), ex.getMessage());
    }

    @Test
    void tooManyJudgeMetricsIsRejected() {
        StringBuilder metrics = new StringBuilder("judge:\n  metrics:\n");
        for (int index = 1; index <= 11; index++) {
            metrics.append("    - key: Метрика-").append(index).append("\n      what: Описание.\n");
        }
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(VALID + metrics, "fix-budget-rounding"));
        Assertions.assertTrue(ex.getMessage().contains("too many judge metrics (max 10)"), ex.getMessage());
    }

    @Test
    void oversizedJudgeMetricKeyAndWhatAreRejected() {
        String longKey = "к".repeat(65);
        String yaml = VALID + "judge:\n  metrics:\n    - key: " + longKey + "\n      what: ok\n";
        ValidationException keyEx = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(yaml, "fix-budget-rounding"));
        Assertions.assertTrue(keyEx.getMessage().contains("at most 64 characters"), keyEx.getMessage());

        String longWhat = "д".repeat(401);
        String yaml2 = VALID + "judge:\n  metrics:\n    - key: Тесты\n      what: " + longWhat + "\n";
        ValidationException whatEx = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(yaml2, "fix-budget-rounding"));
        Assertions.assertTrue(whatEx.getMessage().contains("at most 400 characters"), whatEx.getMessage());
    }
}
