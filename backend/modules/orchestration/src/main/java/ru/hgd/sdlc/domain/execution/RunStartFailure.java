package ru.hgd.sdlc.domain.execution;

import java.util.Set;

/** A committed Run that never entered its first node must be started as a new Run. */
public final class RunStartFailure {
    public static final String REJECTED = "RUN_START_REJECTED";
    public static final String WORKSPACE_UNUSABLE = "RUN_WORKSPACE_UNUSABLE";
    public static final String INTERRUPTED = "RUN_START_INTERRUPTED";
    private static final Set<String> CODES = Set.of(REJECTED, WORKSPACE_UNUSABLE, INTERRUPTED);

    private RunStartFailure() {}

    public static Set<String> nonRecoverableCodes() {
        return CODES;
    }

    public static boolean isNonRecoverable(String errorCode) {
        return errorCode != null && CODES.contains(errorCode);
    }
}
