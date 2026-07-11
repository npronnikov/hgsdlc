package ru.hgd.sdlc.application.execution.result;

import java.util.List;
import java.util.UUID;

public record GateChangesResult(
        UUID gateId,
        UUID runId,
        String gateKind,
        String gateStatus,
        String statusLabel,
        List<GitChangeEntry> gitChanges,
        List<RunScopeChangeEntry> runScopeChanges,
        int filesChanged,
        int addedLines,
        int removedLines,
        String focusFilePath,
        String reviewBaseHeadSha,
        String reviewHeadSha
) {}
