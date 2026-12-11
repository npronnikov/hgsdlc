package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.annotation.JsonProperty;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.application.settings.port.in.CatalogRepairUseCase;
import ru.hgd.sdlc.application.settings.port.in.SettingsCommandUseCase;
import ru.hgd.sdlc.application.settings.port.in.SettingsQueryUseCase;
import ru.hgd.sdlc.application.settings.query.GetRuntimeAgentCommandQuery;
import ru.hgd.sdlc.application.settings.query.GetRuntimeSettingsQuery;
import ru.hgd.sdlc.application.settings.result.ScmProviderConfigResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/settings")
@RequiredArgsConstructor
public class SettingsController {

    private final SettingsQueryUseCase settingsQueryUseCase;
    private final SettingsCommandUseCase settingsCommandUseCase;
    private final CatalogRepairUseCase catalogRepairUseCase;
    private final SettingsRestMapper mapper;
    private final AuthorizationService authorizationService;
    private final ScmProviderConfigService scmProviderConfigService;

    @GetMapping("/runtime")
    public RuntimeSettingsResponse getRuntimeSettings(@AuthenticationPrincipal User user) {
        authorizationService.requireSettingsView(user);
        SettingsService.RuntimeSettings settings = settingsQueryUseCase.getRuntimeSettings(new GetRuntimeSettingsQuery());
        return mapper.toRuntimeSettingsResponse(settings);
    }

    @GetMapping("/publish-modes")
    public PublishModesResponse getAvailablePublishModes(
            @AuthenticationPrincipal User user,
            @RequestParam(value = "context", required = false) String context,
            @RequestParam(value = "project_id", required = false) UUID projectId
    ) {
        authorizationService.requireSettingsView(user);
        return mapper.toPublishModesResponse(settingsQueryUseCase.listAvailablePublishModes(
                mapper.toListPublishModesQuery(context, projectId)
        ));
    }

    @GetMapping("/runtime/agent-command")
    public AgentCommandResponse getRuntimeAgentCommand(
            @AuthenticationPrincipal User user,
            @RequestParam("coding_agent") String codingAgent
    ) {
        authorizationService.requireSettingsView(user);
        return mapper.toAgentCommandResponse(settingsQueryUseCase.getRuntimeAgentCommand(
                new GetRuntimeAgentCommandQuery(codingAgent)
        ));
    }

    @PutMapping("/runtime")
    public ResponseEntity<RuntimeSettingsResponse> updateRuntimeSettings(
            @RequestBody RuntimeSettingsRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireSettingsEdit(user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        String resolvedAgentLaunchCommand = (request.agentLaunchCommand() == null || request.agentLaunchCommand().isBlank())
                ? null
                : request.agentLaunchCommand();
        SettingsService.RuntimeSettings updated = settingsCommandUseCase.updateRuntimeSettings(
                mapper.toUpdateRuntimeSettingsCommand(
                        request,
                        user == null ? "system" : user.getUsername(),
                        resolvedAgentLaunchCommand
                )
        );
        return ResponseEntity.status(HttpStatus.OK).body(mapper.toRuntimeSettingsResponse(updated));
    }

    @PutMapping("/catalog")
    public ResponseEntity<RuntimeSettingsResponse> updateCatalogSettings(
            @RequestBody CatalogSettingsRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireSettingsEdit(user);
        SettingsService.RuntimeSettings updated = settingsCommandUseCase.updateCatalogSettings(
                mapper.toUpdateCatalogSettingsCommand(request, user == null ? "system" : user.getUsername())
        );
        return ResponseEntity.status(HttpStatus.OK).body(mapper.toRuntimeSettingsResponse(updated));
    }

    @PutMapping("/catalog/repair")
    public ResponseEntity<RepairResponse> repairCatalog(
            @RequestBody(required = false) RepairRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireSettingsEdit(user);
        return ResponseEntity.status(HttpStatus.OK).body(mapper.toRepairResponse(catalogRepairUseCase.repairCatalog(
                mapper.toRepairCatalogCommand(user == null ? "system" : user.getUsername(), request)
        )));
    }

    @GetMapping("/scm-providers")
    public List<ScmProviderConfigResponse> listScmProviders(@AuthenticationPrincipal User user) {
        authorizationService.requireSettingsView(user);
        return scmProviderConfigService.list().stream()
                .map(ScmProviderConfigResponse::from)
                .toList();
    }

    @PostMapping("/scm-providers")
    @ResponseStatus(HttpStatus.CREATED)
    public ScmProviderConfigResponse createScmProvider(
            @RequestBody ScmProviderConfigRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireSettingsEdit(user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        return ScmProviderConfigResponse.from(scmProviderConfigService.create(
                request.name(),
                request.scmProvider(),
                request.apiBaseUrl(),
                request.username(),
                request.apiToken()
        ));
    }

    @PatchMapping("/scm-providers/{id}")
    public ScmProviderConfigResponse updateScmProvider(
            @PathVariable UUID id,
            @RequestBody ScmProviderConfigRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireSettingsEdit(user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        return ScmProviderConfigResponse.from(scmProviderConfigService.update(
                id,
                request.name(),
                request.scmProvider(),
                request.apiBaseUrl(),
                request.username(),
                request.apiToken()
        ));
    }

    @DeleteMapping("/scm-providers/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteScmProvider(
            @PathVariable UUID id,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireSettingsEdit(user);
        scmProviderConfigService.delete(id, user == null ? "system" : user.getUsername());
    }

    // ---- Request / Response types ----

    public record RuntimeSettingsRequest(
            @JsonProperty("workspace_root") String workspaceRoot,
            @JsonProperty("coding_agent") String codingAgent,
            @JsonProperty("default_coding_model") String defaultCodingModel,
            @JsonProperty("ai_timeout_seconds") Integer aiTimeoutSeconds,
            @JsonProperty("acp_idle_timeout_seconds") Integer acpIdleTimeoutSeconds,
            @JsonProperty("acp_gate_idle_timeout_seconds") Integer acpGateIdleTimeoutSeconds,
            @JsonProperty("acp_max_live_processes") Integer acpMaxLiveProcesses,
            @JsonProperty("assistant_max_sessions") Integer assistantMaxSessions,
            @JsonProperty("benchmark_max_sessions") Integer benchmarkMaxSessions,
            @JsonProperty("assistant_chars_per_token") Integer assistantCharsPerToken,
            @JsonProperty("assistant_staleness_margin_tokens") Integer assistantStalenessMarginTokens,
            @JsonProperty("assistant_turn_timeout_seconds") Integer assistantTurnTimeoutSeconds,
            @JsonProperty("disk_min_free_gb") Integer diskMinFreeGb,
            @JsonProperty("workspace_retention_days_terminal") Integer workspaceRetentionDaysTerminal,
            @JsonProperty("workspace_retention_days_active") Integer workspaceRetentionDaysActive,
            @JsonProperty("workspace_cleanup_cron") String workspaceCleanupCron,
            @JsonProperty("server_metric_interval_seconds") Integer serverMetricIntervalSeconds,
            @JsonProperty("server_metric_retention_days") Integer serverMetricRetentionDays,
            @JsonProperty("allow_parallel_runs") Boolean allowParallelRuns,
            @JsonProperty("prompt_language") String promptLanguage,
            @JsonProperty("agent_launch_command") String agentLaunchCommand,
            @JsonProperty("agent_settings_json") String agentSettingsJson,
            @JsonProperty("agent_settings_json_enabled") Boolean agentSettingsJsonEnabled,
            @JsonProperty("agent_login_shell_enabled") Boolean agentLoginShellEnabled,
            @JsonProperty("bench_judge_flow") String benchJudgeFlow
    ) {}

    public record RuntimeSettingsResponse(
            @JsonProperty("workspace_root") String workspaceRoot,
            @JsonProperty("coding_agent") String codingAgent,
            @JsonProperty("default_coding_model") String defaultCodingModel,
            @JsonProperty("ai_timeout_seconds") int aiTimeoutSeconds,
            @JsonProperty("acp_idle_timeout_seconds") int acpIdleTimeoutSeconds,
            @JsonProperty("acp_gate_idle_timeout_seconds") int acpGateIdleTimeoutSeconds,
            @JsonProperty("acp_max_live_processes") int acpMaxLiveProcesses,
            @JsonProperty("assistant_max_sessions") int assistantMaxSessions,
            @JsonProperty("benchmark_max_sessions") int benchmarkMaxSessions,
            @JsonProperty("assistant_chars_per_token") int assistantCharsPerToken,
            @JsonProperty("assistant_staleness_margin_tokens") int assistantStalenessMarginTokens,
            @JsonProperty("assistant_turn_timeout_seconds") int assistantTurnTimeoutSeconds,
            @JsonProperty("disk_min_free_gb") int diskMinFreeGb,
            @JsonProperty("workspace_retention_days_terminal") int workspaceRetentionDaysTerminal,
            @JsonProperty("workspace_retention_days_active") int workspaceRetentionDaysActive,
            @JsonProperty("workspace_cleanup_cron") String workspaceCleanupCron,
            @JsonProperty("server_metric_interval_seconds") int serverMetricIntervalSeconds,
            @JsonProperty("server_metric_retention_days") int serverMetricRetentionDays,
            @JsonProperty("allow_parallel_runs") boolean allowParallelRuns,
            @JsonProperty("prompt_language") String promptLanguage,
            @JsonProperty("agent_launch_command") String agentLaunchCommand,
            @JsonProperty("agent_settings_json") String agentSettingsJson,
            @JsonProperty("agent_settings_json_template") String agentSettingsJsonTemplate,
            @JsonProperty("agent_settings_json_enabled") boolean agentSettingsJsonEnabled,
            @JsonProperty("agent_login_shell_enabled") boolean agentLoginShellEnabled,
            @JsonProperty("bench_judge_flow") String benchJudgeFlow,
            @JsonProperty("catalog_repo_url") String catalogRepoUrl,
            @JsonProperty("catalog_default_branch") String catalogDefaultBranch,
            @JsonProperty("catalog_verify_checksum") boolean catalogVerifyChecksum,
            @JsonProperty("publish_mode") String publishMode,
            @JsonProperty("git_ssh_private_key") String gitSshPrivateKey,
            @JsonProperty("git_ssh_public_key") String gitSshPublicKey,
            @JsonProperty("git_ssh_passphrase") String gitSshPassphrase,
            @JsonProperty("git_certificate") String gitCertificate,
            @JsonProperty("git_certificate_key") String gitCertificateKey,
            @JsonProperty("catalog_scm_provider_id") UUID catalogScmProviderId,
            @JsonProperty("local_git_username") String localGitUsername,
            @JsonProperty("local_git_email") String localGitEmail,
            @JsonProperty("scm_providers") List<ScmProviderOptionResponse> scmProviders,
            @JsonProperty("retryable_node_error_codes") List<String> retryableNodeErrorCodes,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("updated_by") String updatedBy
    ) {}

    public record ScmProviderOptionResponse(
            @JsonProperty("value") String value,
            @JsonProperty("label") String label,
            @JsonProperty("default_provider") boolean defaultProvider,
            @JsonProperty("default_api_base_url") String defaultApiBaseUrl
    ) {}

    public record AgentCommandResponse(
            @JsonProperty("coding_agent") String codingAgent,
            @JsonProperty("agent_launch_command") String agentLaunchCommand,
            @JsonProperty("agent_settings_json") String agentSettingsJson,
            @JsonProperty("agent_settings_json_template") String agentSettingsJsonTemplate,
            @JsonProperty("agent_settings_json_enabled") boolean agentSettingsJsonEnabled
    ) {}

    public record PublishModesResponse(
            @JsonProperty("options") List<PublishModeOptionResponse> options
    ) {}

    public record PublishModeOptionResponse(
            @JsonProperty("code") String code,
            @JsonProperty("label") String label,
            @JsonProperty("enabled") boolean enabled
    ) {}

    public record CatalogSettingsRequest(
            @JsonProperty("catalog_repo_url") String catalogRepoUrl,
            @JsonProperty("catalog_default_branch") String catalogDefaultBranch,
            @JsonProperty("catalog_verify_checksum") Boolean catalogVerifyChecksum,
            @JsonProperty("publish_mode") String publishMode,
            @JsonProperty("git_ssh_private_key") String gitSshPrivateKey,
            @JsonProperty("git_ssh_public_key") String gitSshPublicKey,
            @JsonProperty("git_ssh_passphrase") String gitSshPassphrase,
            @JsonProperty("git_certificate") String gitCertificate,
            @JsonProperty("git_certificate_key") String gitCertificateKey,
            @JsonProperty("catalog_scm_provider_id") UUID catalogScmProviderId,
            @JsonProperty("local_git_username") String localGitUsername,
            @JsonProperty("local_git_email") String localGitEmail
    ) {}

    public record RepairResponse(
            @JsonProperty("status") String status,
            @JsonProperty("message") String message,
            @JsonProperty("started_at") Instant startedAt,
            @JsonProperty("finished_at") Instant finishedAt,
            @JsonProperty("mode") String mode,
            @JsonProperty("requested_by") String requestedBy,
            @JsonProperty("scanned_skills") int scannedSkills,
            @JsonProperty("scanned_subagents") int scannedSubagents,
            @JsonProperty("scanned_flows") int scannedFlows,
            @JsonProperty("inserted") int inserted,
            @JsonProperty("updated") int updated,
            @JsonProperty("skipped") int skipped,
            @JsonProperty("errors") List<RepairErrorItem> errors
    ) {}

    public record RepairRequest(
            @JsonProperty("mode") String mode
    ) {}

    public record RepairErrorItem(
            @JsonProperty("path") String path,
            @JsonProperty("message") String message
    ) {}

    public record ScmProviderConfigRequest(
            @JsonProperty("name") String name,
            @JsonProperty("scm_provider") String scmProvider,
            @JsonProperty("api_base_url") String apiBaseUrl,
            @JsonProperty("username") String username,
            @JsonProperty("api_token") String apiToken
    ) {}

    public record ScmProviderConfigResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("name") String name,
            @JsonProperty("scm_provider") String scmProvider,
            @JsonProperty("api_base_url") String apiBaseUrl,
            @JsonProperty("username") String username,
            @JsonProperty("token_masked") boolean tokenMasked,
            @JsonProperty("enabled") boolean enabled,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("resource_version") long resourceVersion
    ) {
        static ScmProviderConfigResponse from(ScmProviderConfigResult result) {
            return new ScmProviderConfigResponse(
                    result.id(),
                    result.name(),
                    result.scmProvider(),
                    result.apiBaseUrl(),
                    result.username(),
                    result.tokenMasked(),
                    result.enabled(),
                    result.createdAt(),
                    result.updatedAt(),
                    result.resourceVersion()
            );
        }
    }
}
