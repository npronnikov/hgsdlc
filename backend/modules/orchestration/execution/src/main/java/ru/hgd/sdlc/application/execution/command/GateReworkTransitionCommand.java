package ru.hgd.sdlc.application.execution.command;

import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService.RevisitSelection;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;

import java.util.List;
import java.util.UUID;

public record GateReworkTransitionCommand(
        UUID runId,
        UUID gateId,
        UUID gateNodeExecutionId,
        String sourceNodeId,
        String sourceRoute,
        String targetNodeId,
        String targetNodeKind,
        String actorId,
        String reworkMode,
        String comment,
        String reworkInstruction,
        boolean keepChanges,
        String sessionPolicyRequested,
        String sessionPolicyEffective,
        List<UUID> reviewedArtifactVersionIds,
        String stepSummaryJson,
        String preAttemptSha,
        String checkpointRef,
        List<UUID> invalidatedExecutionIds,
        List<String> invalidatedNodeIds,
        RevisitSelection selection,
        long expectedGateVersion,
        GateStatus expectedGateStatus,
        GateKind expectedGateKind,
        long expectedRunVersion,
        long expectedNodeExecutionVersion,
        String expectedNodeKind
) {
}
