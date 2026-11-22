package ru.hgd.sdlc.domain.catalog.workflow;

import ru.hgd.sdlc.domain.shared.util.LogicalPathUtil;

public final class StepSummaryFile {
    public static final String NAME = "step-summary.json";

    private StepSummaryFile() {}

    public static boolean isReservedPath(String attemptRelativePath) {
        return NAME.equalsIgnoreCase(LogicalPathUtil.normalizeRelative(attemptRelativePath));
    }
}
