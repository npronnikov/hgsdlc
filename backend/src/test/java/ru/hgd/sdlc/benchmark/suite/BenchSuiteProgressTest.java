package ru.hgd.sdlc.benchmark.suite;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.benchmark.port.result.JudgeOutRecord;
import ru.hgd.sdlc.application.benchmark.port.result.SuiteSummaryView;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteConfig;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteService;
import ru.hgd.sdlc.domain.benchmark.BenchCellEntity;
import ru.hgd.sdlc.domain.benchmark.BenchCellStatus;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteEntity;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteStatus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Производные величины: agg/needsHuman/nUnknown клетки, avgByCand, verdict win/tie/none. */
class BenchSuiteProgressTest {

    private static final UUID SUITE_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID TASK_1 = UUID.fromString("22222222-2222-2222-2222-222222222221");
    private static final UUID TASK_2 = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private final BenchSuiteService service = new BenchSuiteService(
            Mockito.mock(BenchSuiteRepository.class), null, null, null, null, null, null, null, null,
            null, null, null, Mockito.mock(TransactionTemplate.class));

    // ── agg клетки (макет §4.1) ───────────────────────────────────────────────

    @Test
    void aggIsMeanOfKnownScoresRoundedToTenth() {
        List<JudgeOutRecord> records = List.of(
                new JudgeOutRecord("Соответствие ТЗ", 5.0, null, null, null, null, null),
                new JudgeOutRecord("Безопасность", 4.23, null, null, null, null, null));
        Assertions.assertEquals(4.6, BenchSuiteService.agg(records, false));
    }

    @Test
    void aggIsNullWhenJudgeFailedOrNothingKnown() {
        List<JudgeOutRecord> records = List.of(
                new JudgeOutRecord("Соответствие ТЗ", 5.0, null, null, null, null, null));
        Assertions.assertNull(BenchSuiteService.agg(records, true));
        List<JudgeOutRecord> unknowns = List.of(
                new JudgeOutRecord("Соответствие ТЗ", null, null, "no_etalon", null, null, null));
        Assertions.assertNull(BenchSuiteService.agg(unknowns, false));
        Assertions.assertNull(BenchSuiteService.agg(List.of(), false));
    }

    @Test
    void nUnknownCountsNullScoresOrWholeVerdictOnJudgeFailure() {
        List<JudgeOutRecord> records = List.of(
                new JudgeOutRecord("a", null, null, "no_etalon", null, null, null),
                new JudgeOutRecord("b", 3.0, null, null, null, null, null),
                new JudgeOutRecord("c", null, null, "judge_failed", null, null, null));
        Assertions.assertEquals(2, BenchSuiteService.nUnknown(records, false));
        Assertions.assertEquals(3, BenchSuiteService.nUnknown(records, true));
    }

    @Test
    void needsHumanIsAnyRecordFlag() {
        Assertions.assertTrue(BenchSuiteService.needsHuman(List.of(
                new JudgeOutRecord("a", 2.0, "требует человека", null, true, null, null))));
        Assertions.assertFalse(BenchSuiteService.needsHuman(List.of(
                new JudgeOutRecord("a", 2.0, null, null, false, null, null))));
    }

    @Test
    void parseJudgeOutToleratesUnknownFields() {
        List<JudgeOutRecord> records = BenchSuiteService.parseJudgeOut(
                "[{\"key\":\"Безопасность\",\"score\":2.0,\"u\":\"x\",\"note\":\"n\"}]");
        Assertions.assertEquals(1, records.size());
        Assertions.assertEquals("Безопасность", records.getFirst().key());
        Assertions.assertTrue(BenchSuiteService.parseJudgeOut(null).isEmpty());
    }

    // ── verdict / avgByCand (макет §4.5) ──────────────────────────────────────

    private static BenchSuiteConfig config(int variantCount) {
        List<BenchSuiteConfig.Variant> variants = new ArrayList<>();
        for (int i = 0; i < variantCount; i++) {
            variants.add(new BenchSuiteConfig.Variant(i, "v" + (i + 1), "V" + (i + 1),
                    "bench-impl", "3.1.0", null));
        }
        Map<String, BenchSuiteConfig.TaskSnapshot> tasks = new LinkedHashMap<>();
        tasks.put(TASK_1.toString(), new BenchSuiteConfig.TaskSnapshot(
                "t1", "T1", "main", null, "h1", "инструкция", List.of()));
        tasks.put(TASK_2.toString(), new BenchSuiteConfig.TaskSnapshot(
                "t2", "T2", "main", null, "h2", "инструкция", List.of()));
        return new BenchSuiteConfig(BenchSuiteConfig.SCHEMA, variants, tasks,
                new BenchSuiteConfig.Judge("bench-judge", "1.0", null));
    }

    private static BenchCellEntity cell(String variantKey, UUID taskId, Double agg, BenchCellStatus status) {
        String judgeOut = agg == null && status == BenchCellStatus.DONE
                ? "[{\"key\":\"k\",\"score\":null,\"u\":\"no_etalon\"}]"
                : agg == null ? null
                : "[{\"key\":\"a\",\"score\":" + agg + "},{\"key\":\"b\",\"score\":" + agg + "}]";
        return BenchCellEntity.builder()
                .id(UUID.randomUUID())
                .suiteId(SUITE_ID)
                .variantKey(variantKey)
                .taskId(taskId)
                .attempt(1)
                .status(status)
                .judgeOut(judgeOut)
                .build();
    }

    @Test
    void verdictIsNoneWhileSuiteIsNotTerminal() {
        List<BenchCellEntity> cells = List.of(cell("v1", TASK_1, 4.0, BenchCellStatus.DONE));
        SuiteSummaryView.VerdictView verdict = BenchSuiteService.verdict(
                BenchSuiteStatus.RUNNING, config(2), cells);
        Assertions.assertEquals("none", verdict.kind());
    }

    @Test
    void verdictIsNoneWhenThereIsNoData() {
        List<BenchCellEntity> cells = List.of(
                cell("v1", TASK_1, null, BenchCellStatus.FAILED),
                cell("v2", TASK_1, null, BenchCellStatus.SKIPPED));
        SuiteSummaryView.VerdictView verdict = BenchSuiteService.verdict(
                BenchSuiteStatus.COMPLETED, config(2), cells);
        Assertions.assertEquals("none", verdict.kind());
    }

    @Test
    void verdictWinHasMarginToEtalonWinsAndTies() {
        // v1: avg (3.4+3.4)/2 = 3.4; v2: avg (1.8+1.8)/2 = 1.8 → margin = 3.4 − 5 = −1.6
        List<BenchCellEntity> cells = List.of(
                cell("v1", TASK_1, 3.4, BenchCellStatus.DONE),
                cell("v1", TASK_2, 3.4, BenchCellStatus.DONE),
                cell("v2", TASK_1, 1.8, BenchCellStatus.DONE),
                cell("v2", TASK_2, 1.8, BenchCellStatus.DONE));
        SuiteSummaryView.VerdictView verdict = BenchSuiteService.verdict(
                BenchSuiteStatus.COMPLETED, config(2), cells);
        Assertions.assertEquals("win", verdict.kind());
        Assertions.assertEquals(0, verdict.glyphOrdinal());
        Assertions.assertEquals(-1.6, verdict.margin());
        Assertions.assertEquals("2/2", verdict.wins());
        Assertions.assertEquals(0, verdict.ties());
    }

    @Test
    void verdictTieWhenAllCandidatesWithDataAreEqual() {
        List<BenchCellEntity> cells = List.of(
                cell("v1", TASK_1, 4.0, BenchCellStatus.DONE),
                cell("v2", TASK_1, 4.0, BenchCellStatus.DONE));
        SuiteSummaryView.VerdictView verdict = BenchSuiteService.verdict(
                BenchSuiteStatus.CANCELLED, config(2), cells);
        Assertions.assertEquals("tie", verdict.kind());
        Assertions.assertEquals(0.0, verdict.delta());
    }

    @Test
    void tieRequiresRoundedEquality() {
        // сырые средние 4.01 и 3.995 различаются, но после округления 0.1 равны → ничья
        List<BenchCellEntity> cells = List.of(
                cell("v1", TASK_1, 4.0, BenchCellStatus.DONE),
                cell("v1", TASK_2, 4.02, BenchCellStatus.DONE),
                cell("v2", TASK_1, 3.99, BenchCellStatus.DONE),
                cell("v2", TASK_2, 4.0, BenchCellStatus.DONE));
        SuiteSummaryView.VerdictView verdict = BenchSuiteService.verdict(
                BenchSuiteStatus.COMPLETED, config(2), cells);
        Assertions.assertEquals("tie", verdict.kind());
        Assertions.assertEquals(0.0, verdict.delta());
    }

    @Test
    void verdictCountsTiedRowsAsTiesNotWins() {
        // строка 1 — ничья 4.0/4.0; строка 2 — победа v2; avg: v1 4.5, v2 3.5 → win v1, wins 1/2, ties 1
        List<BenchCellEntity> cells = List.of(
                cell("v1", TASK_1, 4.0, BenchCellStatus.DONE),
                cell("v2", TASK_1, 4.0, BenchCellStatus.DONE),
                cell("v1", TASK_2, 5.0, BenchCellStatus.DONE),
                cell("v2", TASK_2, 3.0, BenchCellStatus.DONE));
        SuiteSummaryView.VerdictView verdict = BenchSuiteService.verdict(
                BenchSuiteStatus.COMPLETED, config(2), cells);
        Assertions.assertEquals("win", verdict.kind());
        Assertions.assertEquals(0, verdict.glyphOrdinal());
        Assertions.assertEquals(-0.5, verdict.margin());
        Assertions.assertEquals("1/2", verdict.wins());
        Assertions.assertEquals(1, verdict.ties());
    }

    @Test
    void judgeFailedCellsHaveNoAggAndDoNotFeedAverages() {
        BenchCellEntity failed = cell("v1", TASK_1, null, BenchCellStatus.DONE);
        failed.setJudgeFailed(true);
        failed.setJudgeOut("[{\"key\":\"a\",\"score\":null,\"u\":\"judge_failed\"}]");
        List<BenchCellEntity> cells = List.of(
                failed,
                cell("v1", TASK_2, 5.0, BenchCellStatus.DONE),
                cell("v2", TASK_1, 4.0, BenchCellStatus.DONE),
                cell("v2", TASK_2, 4.0, BenchCellStatus.DONE));
        BenchSuiteService.Aggregates aggregates = service.aggregate(
                BenchSuiteEntity.builder()
                        .id(SUITE_ID).name("s").configJson("{}").status(BenchSuiteStatus.COMPLETED).build(),
                config(2), cells);
        Assertions.assertEquals(5.0, aggregates.avgByCand().get(0));
        Assertions.assertEquals(1, aggregates.nReady().get(0));
        Assertions.assertEquals(4.0, aggregates.avgByCand().get(1));
        Assertions.assertEquals(2, aggregates.nReady().get(1));
        Assertions.assertEquals(4, aggregates.doneCount());
        Assertions.assertEquals(4, aggregates.okCount());
    }

    @Test
    void byCandCountsTerminalCellsPerCandidate() {
        List<BenchCellEntity> cells = List.of(
                cell("v1", TASK_1, 5.0, BenchCellStatus.DONE),
                cell("v1", TASK_2, null, BenchCellStatus.RUNNING),
                cell("v2", TASK_1, null, BenchCellStatus.SKIPPED),
                cell("v2", TASK_2, 4.0, BenchCellStatus.FAILED));
        BenchSuiteService.Aggregates aggregates = service.aggregate(
                BenchSuiteEntity.builder()
                        .id(SUITE_ID).name("s").configJson("{}").status(BenchSuiteStatus.RUNNING).build(),
                config(2), cells);
        Assertions.assertEquals(List.of(1, 2), aggregates.byCand());
        Assertions.assertEquals(3, aggregates.doneCount());
        Assertions.assertEquals(1, aggregates.okCount());
    }

    @Test
    void round1RoundsHalfUpLikeTheMockup() {
        Assertions.assertEquals(0.3, BenchSuiteService.round1(0.25));
        Assertions.assertEquals(4.6, BenchSuiteService.round1(4.599));
        Assertions.assertEquals(-1.5, BenchSuiteService.round1(-1.55));
    }
}
