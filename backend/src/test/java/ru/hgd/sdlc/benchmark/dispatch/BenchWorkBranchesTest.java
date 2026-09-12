package ru.hgd.sdlc.benchmark.dispatch;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.benchmark.suite.BenchWorkBranches;

import java.util.UUID;

class BenchWorkBranchesTest {

    private static final UUID SUITE_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID CELL_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");

    @Test
    void cellAndJudgeBranchesAreDeterministicAndDistinct() {
        String cell = BenchWorkBranches.cellWorkBranch(SUITE_ID, CELL_ID, 1);
        String judge = BenchWorkBranches.judgeWorkBranch(SUITE_ID, CELL_ID, 2);
        Assertions.assertEquals("bench/111111111111/" + CELL_ID + "/1", cell);
        Assertions.assertEquals("bench-judge/111111111111/" + CELL_ID + "/2", judge);
        Assertions.assertEquals(cell, BenchWorkBranches.cellWorkBranch(SUITE_ID, CELL_ID, 1));
        Assertions.assertNotEquals(cell, judge);
    }

    @Test
    void attemptChangesBranch() {
        Assertions.assertNotEquals(
                BenchWorkBranches.cellWorkBranch(SUITE_ID, CELL_ID, 1),
                BenchWorkBranches.cellWorkBranch(SUITE_ID, CELL_ID, 2));
    }

    @Test
    void suitePrefixMatchesCellBranches() {
        Assertions.assertTrue(BenchWorkBranches.cellWorkBranch(SUITE_ID, CELL_ID, 1)
                .startsWith(BenchWorkBranches.suiteBranchPrefix(SUITE_ID)));
    }
}
