package ru.hgd.sdlc.lab.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;

import java.util.List;
import java.util.UUID;

/** Durable acceptance-time data. Applying this command never rebuilds discussion from live tables. */
public record AcceptedReworkSnapshot(ReworkGateCommand requestedCommand, ReworkGateCommand command, String instruction, String targetNodeId,
        List<UUID> includedCommentIds, JsonNode discussion, JsonNode sourceAttempts, JsonNode checkpointEvidence, UUID gateAttemptId,
        long assignmentVersion, long discussionVersion) {
    public AcceptedReworkSnapshot { includedCommentIds = List.copyOf(includedCommentIds); }
}
