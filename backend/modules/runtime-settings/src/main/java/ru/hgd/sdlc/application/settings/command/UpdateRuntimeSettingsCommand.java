package ru.hgd.sdlc.application.settings.command;

public record UpdateRuntimeSettingsCommand(
        String workspaceRoot,
        String codingAgent,
        String defaultCodingModel,
        Integer aiTimeoutSeconds,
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
        Integer schedulerHistoryRetentionDays,
        Integer assistantChatRetentionDays,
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
