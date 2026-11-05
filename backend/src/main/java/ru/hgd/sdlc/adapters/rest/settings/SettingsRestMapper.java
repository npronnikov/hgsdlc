package ru.hgd.sdlc.adapters.rest.settings;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.config.RuntimeRetryProperties;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderOption;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.settings.CatalogService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.command.RepairCatalogCommand;
import ru.hgd.sdlc.application.settings.command.UpdateCatalogSettingsCommand;
import ru.hgd.sdlc.application.settings.command.UpdateRuntimeSettingsCommand;
import ru.hgd.sdlc.application.settings.query.ListPublishModesQuery;

import java.util.List;

@Component
public class SettingsRestMapper {
    private final ScmProviderRegistry scmProviderRegistry;
    private final RuntimeRetryProperties runtimeRetryProperties;

    public SettingsRestMapper(ScmProviderRegistry scmProviderRegistry, RuntimeRetryProperties runtimeRetryProperties) {
        this.scmProviderRegistry = scmProviderRegistry;
        this.runtimeRetryProperties = runtimeRetryProperties;
    }

    public ListPublishModesQuery toListPublishModesQuery(String context, java.util.UUID projectId) {
        return new ListPublishModesQuery(context, projectId);
    }

    public UpdateRuntimeSettingsCommand toUpdateRuntimeSettingsCommand(
            SettingsController.RuntimeSettingsRequest request,
            String actorId,
            String resolvedAgentLaunchCommand
    ) {
        return new UpdateRuntimeSettingsCommand(
                request.workspaceRoot(),
                request.codingAgent(),
                request.defaultCodingModel(),
                request.aiTimeoutSeconds(),
                request.acpIdleTimeoutSeconds(),
                request.acpGateIdleTimeoutSeconds(),
                request.acpMaxLiveProcesses(),
                request.assistantMaxSessions(),
                request.assistantCharsPerToken(),
                request.assistantStalenessMarginTokens(),
                request.assistantTurnTimeoutSeconds(),
                request.diskMinFreeGb(),
                request.workspaceRetentionDaysTerminal(),
                request.workspaceRetentionDaysActive(),
                request.workspaceCleanupCron(),
                request.serverMetricIntervalSeconds(),
                request.serverMetricRetentionDays(),
                request.allowParallelRuns(),
                request.promptLanguage(),
                resolvedAgentLaunchCommand,
                request.agentSettingsJson(),
                request.agentSettingsJsonEnabled(),
                request.agentLoginShellEnabled(),
                request.benchJudgeFlow(),
                actorId
        );
    }

    public UpdateCatalogSettingsCommand toUpdateCatalogSettingsCommand(
            SettingsController.CatalogSettingsRequest request,
            String actorId
    ) {
        return new UpdateCatalogSettingsCommand(
                request.catalogRepoUrl(),
                request.catalogDefaultBranch(),
                request.catalogVerifyChecksum(),
                request.publishMode(),
                request.gitSshPrivateKey(),
                request.gitSshPublicKey(),
                request.gitSshPassphrase(),
                request.gitCertificate(),
                request.gitCertificateKey(),
                request.catalogScmProviderId(),
                request.localGitUsername(),
                request.localGitEmail(),
                actorId
        );
    }

    public RepairCatalogCommand toRepairCatalogCommand(String actorId, SettingsController.RepairRequest request) {
        return new RepairCatalogCommand(actorId, request == null ? null : request.mode());
    }

    public SettingsController.RuntimeSettingsResponse toRuntimeSettingsResponse(SettingsService.RuntimeSettings settings) {
        return new SettingsController.RuntimeSettingsResponse(
                settings.workspaceRoot(),
                settings.codingAgent(),
                settings.defaultCodingModel(),
                settings.aiTimeoutSeconds(),
                settings.acpIdleTimeoutSeconds(),
                settings.acpGateIdleTimeoutSeconds(),
                settings.acpMaxLiveProcesses(),
                settings.assistantMaxSessions(),
                settings.assistantCharsPerToken(),
                settings.assistantStalenessMarginTokens(),
                settings.assistantTurnTimeoutSeconds(),
                settings.diskMinFreeGb(),
                settings.workspaceRetentionDaysTerminal(),
                settings.workspaceRetentionDaysActive(),
                settings.workspaceCleanupCron(),
                settings.serverMetricIntervalSeconds(),
                settings.serverMetricRetentionDays(),
                settings.allowParallelRuns(),
                settings.promptLanguage(),
                settings.agentLaunchCommand(),
                settings.agentSettingsJson(),
                settings.agentSettingsJsonTemplate(),
                settings.agentSettingsJsonEnabled(),
                settings.agentLoginShellEnabled(),
                settings.benchJudgeFlow(),
                settings.catalogRepoUrl(),
                settings.catalogDefaultBranch(),
                settings.catalogVerifyChecksum(),
                settings.publishMode(),
                maskSecret(settings.gitSshPrivateKey()),
                settings.gitSshPublicKey(),
                maskSecret(settings.gitSshPassphrase()),
                settings.gitCertificate(),
                maskSecret(settings.gitCertificateKey()),
                settings.catalogScmProviderId(),
                settings.localGitUsername(),
                settings.localGitEmail(),
                scmProviderRegistry.availableProviders().stream()
                        .map(this::toScmProviderOptionResponse)
                        .toList(),
                runtimeRetryProperties == null ? List.of() : runtimeRetryProperties.getRetryableNodeErrorCodes(),
                settings.updatedAt(),
                settings.updatedBy()
        );
    }

    private SettingsController.ScmProviderOptionResponse toScmProviderOptionResponse(ScmProviderOption option) {
        return new SettingsController.ScmProviderOptionResponse(
                option.value(),
                option.label(),
                option.defaultProvider(),
                option.defaultApiBaseUrl()
        );
    }

    private String maskSecret(String value) {
        if (value == null || value.isBlank()) {
            return value;
        }
        return "***";
    }

    public SettingsController.PublishModesResponse toPublishModesResponse(List<SettingsService.PublishModeOption> options) {
        return new SettingsController.PublishModesResponse(
                options.stream()
                        .map((option) -> new SettingsController.PublishModeOptionResponse(option.code(), option.label(), option.enabled()))
                        .toList()
        );
    }

    public SettingsController.AgentCommandResponse toAgentCommandResponse(SettingsService.AgentCommandResult commandResult) {
        return new SettingsController.AgentCommandResponse(
                commandResult.codingAgent(),
                commandResult.agentLaunchCommand(),
                commandResult.agentSettingsJson(),
                commandResult.agentSettingsJsonTemplate(),
                commandResult.agentSettingsJsonEnabled()
        );
    }

    public SettingsController.RepairResponse toRepairResponse(CatalogService.RepairResult result) {
        return new SettingsController.RepairResponse(
                result.status(),
                result.message(),
                result.startedAt(),
                result.finishedAt(),
                result.mode(),
                result.requestedBy(),
                result.scannedSkills(),
                result.scannedSubagents(),
                result.scannedFlows(),
                result.inserted(),
                result.updated(),
                result.skipped(),
                result.errors() == null ? List.of() : result.errors().stream()
                        .map(err -> new SettingsController.RepairErrorItem(
                                err.path(), err.message(), err.code(),
                                err.violations() == null ? List.of() : err.violations()))
                        .toList()
        );
    }
}
