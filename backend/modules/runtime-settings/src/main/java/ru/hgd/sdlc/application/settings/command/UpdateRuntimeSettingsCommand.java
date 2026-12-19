package ru.hgd.sdlc.application.settings.command;

public record UpdateRuntimeSettingsCommand(
        String workspaceRoot,
        String codingAgent,
        String defaultCodingModel,
        Integer aiTimeoutSeconds,
        Integer acpIdleTimeoutSeconds,
        Integer acpGateIdleTimeoutSeconds,
        Integer acpMaxLiveProcesses,
        Integer assistantMaxSessions,
        Integer benchmarkMaxSessions,
        Integer assistantCharsPerToken,
        Integer assistantStalenessMarginTokens,
        Integer assistantTurnTimeoutSeconds,
        Integer diskMinFreeGb,
        Integer workspaceRetentionDaysTerminal,
        Integer workspaceRetentionDaysActive,
        String workspaceCleanupCron,
        Integer serverMetricIntervalSeconds,
        Integer serverMetricRetentionDays,
        Boolean allowParallelRuns,
        String promptLanguage,
        String agentLaunchCommand,
        String agentSettingsJson,
        Boolean agentSettingsJsonEnabled,
        Boolean agentLoginShellEnabled,
        String benchJudgeFlow,
        Boolean runEventsEnabled,
        String actorId
) {
}
