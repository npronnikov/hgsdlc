package ru.hgd.sdlc.application.execution.command;

import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public record GateApprovalTransitionCommand(
        UUID runId,
        UUID gateId,
        UUID nodeExecutionId,
        String nodeId,
        long expectedGateVersion,
        GateStatus expectedGateStatus,
        GateKind expectedGateKind,
        long expectedRunVersion,
        long expectedNodeExecutionVersion,
        String expectedNodeKind,
        String actorId,
        String comment,
        List<UUID> reviewedArtifactVersionIds,
        Map<String, Object> approveCommitAuditPayload,
        String stepSummaryJson,
        String transitionTargetNodeId
) {
}
