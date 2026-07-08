package ru.hgd.sdlc.application.execution.command;

import java.util.Map;
import java.util.List;
import java.util.UUID;

public record CreateRunScheduleCommand(
        UUID projectId,
        String targetBranch,
        String flowCanonicalName,
        String featureRequest,
        String aiSessionMode,
        String publishMode,
        String gateMode,
        String workBranch,
        String prCommitStrategy,
        Map<String, Object> env,
        List<RunOutboundHookEntry> outboundHooks,
        Boolean debugMode,
        String cronExpr,
        String timezone,
        String overlapStrategy,
        String branchPrefix
) {
    public CreateRunScheduleCommand {
        outboundHooks = outboundHooks == null ? List.of() : List.copyOf(outboundHooks);
    }
}
