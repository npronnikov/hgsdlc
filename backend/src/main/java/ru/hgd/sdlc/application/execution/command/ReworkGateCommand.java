package ru.hgd.sdlc.application.execution.command;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.UUID;

public record ReworkGateCommand(
        Long expectedGateVersion,
        String comment,
        String instruction,
        Boolean keepChanges,
        String sessionPolicy,
        List<UUID> reviewedArtifactVersionIds,
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean reviewCommentsIncluded,
        @JsonInclude(JsonInclude.Include.NON_NULL) String expectedDiscussionVersion
) {
    public ReworkGateCommand(Long expectedGateVersion, String comment, String instruction, Boolean keepChanges,
            String sessionPolicy, List<UUID> reviewedArtifactVersionIds) {
        this(expectedGateVersion, comment, instruction, keepChanges, sessionPolicy, reviewedArtifactVersionIds, null);
    }

    public ReworkGateCommand(Long expectedGateVersion, String comment, String instruction, Boolean keepChanges,
            String sessionPolicy, List<UUID> reviewedArtifactVersionIds, Boolean reviewCommentsIncluded) {
        this(expectedGateVersion, comment, instruction, keepChanges, sessionPolicy, reviewedArtifactVersionIds,
                reviewCommentsIncluded, null);
    }
}
