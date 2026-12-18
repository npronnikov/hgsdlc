package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint;

public record FrozenDebugContinuation(RevisitCheckpoint checkpoint, String snapshotJson, String requestBodyJson,
                                      String catalogSnapshotJson) {
    public FrozenDebugContinuation(RevisitCheckpoint checkpoint, String snapshotJson, String requestBodyJson) {
        this(checkpoint, snapshotJson, requestBodyJson, null);
    }
}
