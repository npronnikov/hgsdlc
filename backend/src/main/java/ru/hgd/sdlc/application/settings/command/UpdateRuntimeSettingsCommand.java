package ru.hgd.sdlc.application.settings.command;

public record UpdateRuntimeSettingsCommand(
        String workspaceRoot,
        String codingAgent,
        int aiTimeoutSeconds,
        Boolean allowParallelRuns,
        String promptLanguage,
        String agentLaunchCommand,
        String agentInitCommand,
        Boolean autoInitWhenNoRule,
        String agentSettingsJson,
        Boolean agentSettingsJsonEnabled,
        String actorId
) {
}
