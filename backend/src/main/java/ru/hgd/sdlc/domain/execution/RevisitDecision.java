package ru.hgd.sdlc.domain.execution;

public record RevisitDecision(
        String sourceNodeId,
        String sourceRoute,
        String targetNodeId,
        boolean keepChanges,
        ReworkSessionPolicy sessionPolicy,
        String reworkInstruction,
        String comment,
        boolean appendToFeatureRequest
) {
}
