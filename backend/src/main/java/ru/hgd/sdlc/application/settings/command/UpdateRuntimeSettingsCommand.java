package ru.hgd.sdlc.application.settings.command;

public record UpdateRuntimeSettingsCommand(
        String workspaceRoot,
        String codingAgent,
        int aiTimeoutSeconds,
        Integer acpIdleTimeoutSeconds,
        Integer acpGateIdleTimeoutSeconds,
        Integer acpMaxLiveProcesses,
        Integer assistantMaxSessions,
        Integer assistantCharsPerToken,
        Integer assistantStalenessMarginTokens,
        Integer assistantTurnTimeoutSeconds,
        Boolean allowParallelRuns,
        String promptLanguage,
        String agentLaunchCommand,
        String agentSettingsJson,
        Boolean agentSettingsJsonEnabled,
        Boolean agentLoginShellEnabled,
        String actorId
) {
}
