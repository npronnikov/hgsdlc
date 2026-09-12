package ru.hgd.sdlc.application.benchmark.suite;

import java.util.UUID;

/** Детерминированные bench-ветки: префикс сьюта закрывает crash-окно и даёт одну выборку ранов. */
public final class BenchWorkBranches {

    public static final String CELL_PREFIX = "bench/";
    public static final String JUDGE_PREFIX = "bench-judge/";

    private BenchWorkBranches() {
    }

    public static String shortId(UUID id) {
        return id.toString().replace("-", "").substring(0, 12);
    }

    public static String cellWorkBranch(UUID suiteId, UUID cellId, int attempt) {
        return CELL_PREFIX + shortId(suiteId) + "/" + cellId + "/" + attempt;
    }

    public static String judgeWorkBranch(UUID suiteId, UUID cellId, int attempt) {
        return JUDGE_PREFIX + shortId(suiteId) + "/" + cellId + "/" + attempt;
    }

    public static String suiteBranchPrefix(UUID suiteId) {
        return CELL_PREFIX + shortId(suiteId) + "/";
    }
}
