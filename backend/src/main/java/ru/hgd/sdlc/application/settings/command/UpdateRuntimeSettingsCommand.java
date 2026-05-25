package ru.hgd.sdlc.application.settings.command;

public record UpdateRuntimeSettingsCommand(
        String workspaceRoot,
        String codingAgent,
        int aiTimeoutSeconds,
        Boolean allowParallelRuns,
        String promptLanguage,
        String agentLaunchCommand,
        String agentInitCommand,
        String rulesPolicy,
        String agentSettingsJson,
        Boolean agentSettingsJsonEnabled,
        Boolean agentLoginShellEnabled,
        String actorId
) {
}
