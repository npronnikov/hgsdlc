package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.execution.support.CodingAgents;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.application.settings.mcp.CreateMcpServerSettingCommand;
import ru.hgd.sdlc.application.settings.mcp.McpConnectionCheckResult;
import ru.hgd.sdlc.application.settings.mcp.McpConnectionTestService;
import ru.hgd.sdlc.application.settings.mcp.McpServerPreviewResult;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingRecord;
import ru.hgd.sdlc.application.settings.mcp.McpServerPreviewService;
import ru.hgd.sdlc.application.settings.mcp.McpSettingsService;
import ru.hgd.sdlc.application.settings.mcp.RenderMcpServerPreviewCommand;
import ru.hgd.sdlc.application.settings.mcp.UpdateMcpServerSettingCommand;
import ru.hgd.sdlc.application.settings.port.in.CatalogRepairUseCase;
import ru.hgd.sdlc.application.settings.port.in.SettingsCommandUseCase;
import ru.hgd.sdlc.application.settings.port.in.SettingsQueryUseCase;
import ru.hgd.sdlc.application.settings.query.GetRuntimeAgentCommandQuery;
import ru.hgd.sdlc.application.settings.query.GetRuntimeSettingsQuery;
import ru.hgd.sdlc.application.settings.result.ScmProviderConfigResult;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/settings")
@RequiredArgsConstructor
public class SettingsController {

    private final SettingsQueryUseCase settingsQueryUseCase;
    private final SettingsCommandUseCase settingsCommandUseCase;
    private final CatalogRepairUseCase catalogRepairUseCase;
    private final SettingsRestMapper mapper;
    private final ApiKeyCommandUseCase apiKeyCommandUseCase;
    private final ApiKeyQueryUseCase apiKeyQueryUseCase;
    private final AuthorizationService authorizationService;
    private final ProjectRepository projectRepository;
    private final ScmProviderConfigService scmProviderConfigService;
    private final McpSettingsService mcpSettingsService;
    private final McpServerPreviewService mcpServerPreviewService;
    private final McpConnectionTestService mcpConnectionTestService;
    private final RunModelResolutionService runModelResolutionService;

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

    @GetMapping("/coding-agent/models")
    public CodingAgentModelsResponse getCodingAgentModels(
            @AuthenticationPrincipal User user,
            @RequestParam(value = "coding_agent", required = false) String codingAgent
    ) {
        authorizationService.requireSettingsView(user);
        String agent = codingAgent != null && !codingAgent.isBlank()
                ? codingAgent.trim()
                : settingsQueryUseCase.getRuntimeSettings(new GetRuntimeSettingsQuery()).codingAgent();
        if (agent == null || agent.isBlank()) {
            return new CodingAgentModelsResponse(List.of());
        }
        // wf_68069663 #4: coding_agent — пользовательский query-параметр. Пропускаем к ACP-адаптеру
        // только известных платформе агентов: произвольные ключи неограниченно растили кэш каталога
        // моделей, а каждый новый ключ порождал реальный ACP-процесс (spawn-DoS).
        String normalizedAgent = TextUtil.normalize(agent);
        if (!CodingAgents.isSupported(normalizedAgent)) {
            throw new ValidationException("Unsupported coding_agent: " + agent);
        }
        List<CodingAgentModelResponse> models = runModelResolutionService.loadModels(normalizedAgent).stream()
                .map(CodingAgentModelResponse::from)
                .toList();
        return new CodingAgentModelsResponse(models);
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

    @GetMapping("/mcp-servers")
    public List<McpServerSettingResponse> listMcpServers(@AuthenticationPrincipal User user) {
        authorizationService.requireSettingsView(user);
        return mcpSettingsService.list().stream()
                .map(McpServerSettingResponse::from)
                .toList();
    }

    @PostMapping("/mcp-servers")
    public ResponseEntity<McpServerSettingResponse> createMcpServer(
            @RequestBody McpServerSettingRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireMcpSettingsEdit(user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        McpServerSettingRecord created = mcpSettingsService.create(new CreateMcpServerSettingCommand(
                request.canonicalName(),
                request.description(),
                request.enabled() == null || request.enabled(),
                request.config()
        ), user);
        return ResponseEntity.status(HttpStatus.CREATED).body(McpServerSettingResponse.from(created));
    }

    @PostMapping("/mcp-servers/render-preview")
    public McpServerPreviewResponse renderMcpServerPreview(
            @RequestBody McpServerPreviewRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireMcpSettingsEdit(user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        return McpServerPreviewResponse.from(mcpServerPreviewService.render(new RenderMcpServerPreviewCommand(
                request.codingAgent(),
                request.canonicalName(),
                request.config()
        )));
    }

    @PostMapping("/mcp-servers/test-connection")
    public McpConnectionTestResponse testMcpConnection(
            @RequestBody McpConnectionTestRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireMcpSettingsEdit(user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        McpConnectionCheckResult result = mcpConnectionTestService.test(
                request.canonicalName(), request.config(), request.serverId(), null);
        return McpConnectionTestResponse.from(result);
    }

    @PutMapping("/mcp-servers/{id}")
    public McpServerSettingResponse updateMcpServer(
            @PathVariable UUID id,
            @RequestBody McpServerSettingRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireMcpSettingsEdit(user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        return McpServerSettingResponse.from(mcpSettingsService.update(id, new UpdateMcpServerSettingCommand(
                request.canonicalName(),
                request.description(),
                request.enabled() == null || request.enabled(),
                request.config(),
                request.resourceVersion()
        ), user));
    }

    @PatchMapping("/mcp-servers/{id}/enabled")
    public McpServerSettingResponse setMcpServerEnabled(
            @PathVariable UUID id,
            @RequestBody McpServerEnabledRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireMcpSettingsEdit(user);
        if (request == null || request.enabled() == null) {
            throw new ValidationException("enabled is required");
        }
        return McpServerSettingResponse.from(mcpSettingsService.setEnabled(id, request.enabled(), request.resourceVersion(), user));
    }

    @DeleteMapping("/mcp-servers/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteMcpServer(
            @PathVariable UUID id,
            @RequestParam("resource_version") Long resourceVersion,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireMcpSettingsEdit(user);
        mcpSettingsService.delete(id, resourceVersion);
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

    // ---- API Keys ----

    @GetMapping("/api-keys")
    public List<ApiKeyResponse> listApiKeys(@AuthenticationPrincipal User user) {
        authorizationService.requireSettingsView(user);
        List<ApiKeyEntity> keys = apiKeyQueryUseCase.listApiKeys();
        Map<String, AllowedProjectResponse> projectsById = resolveAllowedProjects(keys);
        return keys.stream()
                .map((key) -> ApiKeyResponse.from(key, projectsById))
                .toList();
    }

    @PostMapping("/api-keys")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiKeyCreateResponse createApiKey(
            @RequestBody ApiKeyCreateRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireUsersManage(user);
        if (request.name() == null || request.name().isBlank()) {
            throw new ValidationException("name is required");
        }
        if (request.expiresAt() == null) {
            throw new ValidationException("expires_at is required");
        }
        if (request.allowedProjectIds() == null || request.allowedProjectIds().isEmpty()) {
            throw new ValidationException("allowed_project_ids must contain at least one project id");
        }
        String actor = user == null ? "system" : user.getUsername();
        ApiKeyCommandUseCase.CreateApiKeyResult result = apiKeyCommandUseCase.createApiKey(
                request.name(), request.expiresAt(), request.allowedProjectIds(), actor
        );
        Map<String, AllowedProjectResponse> projectsById = resolveAllowedProjects(List.of(result.key()));
        return new ApiKeyCreateResponse(ApiKeyResponse.from(result.key(), projectsById), result.plaintext());
    }

    /** Редактирование списка проектов ключа: тело — новый набор целиком. */
    @PutMapping("/api-keys/{id}/projects")
    public ApiKeyResponse updateApiKeyProjects(
            @PathVariable UUID id,
            @RequestBody ApiKeyProjectsRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireUsersManage(user);
        if (request == null || request.allowedProjectIds() == null || request.allowedProjectIds().isEmpty()) {
            throw new ValidationException("allowed_project_ids must contain at least one project id");
        }
        ApiKeyEntity updated = apiKeyCommandUseCase.updateApiKeyProjects(id, request.allowedProjectIds());
        Map<String, AllowedProjectResponse> projectsById = resolveAllowedProjects(List.of(updated));
        return ApiKeyResponse.from(updated, projectsById);
    }

    @PostMapping("/api-keys/{id}/revoke")
    public ApiKeyResponse revokeApiKey(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        authorizationService.requireUsersManage(user);
        ApiKeyEntity revoked = apiKeyCommandUseCase.revokeApiKey(id);
        Map<String, AllowedProjectResponse> projectsById = resolveAllowedProjects(List.of(revoked));
        return ApiKeyResponse.from(revoked, projectsById);
    }

    private Map<String, AllowedProjectResponse> resolveAllowedProjects(List<ApiKeyEntity> keys) {
        Set<UUID> projectIds = keys.stream()
                .flatMap((key) -> key.getAllowedProjectIds().stream())
                .map(this::parseProjectId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());

        Map<String, AllowedProjectResponse> projectsById = new LinkedHashMap<>();
        for (Project project : projectRepository.findAllById(projectIds)) {
            projectsById.put(project.getId().toString(), new AllowedProjectResponse(project.getId(), project.getName()));
        }
        return projectsById;
    }

    private UUID parseProjectId(String rawId) {
        try {
            return rawId == null || rawId.isBlank() ? null : UUID.fromString(rawId);
        } catch (IllegalArgumentException ex) {
            return null;
        }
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

    public record CodingAgentModelsResponse(
            @JsonProperty("models") List<CodingAgentModelResponse> models
    ) {}

    public record CodingAgentModelResponse(
            @JsonProperty("model_id") String modelId,
            @JsonProperty("name") String name,
            @JsonProperty("description") String description
    ) {
        static CodingAgentModelResponse from(AcpModelInfo model) {
            return new CodingAgentModelResponse(model.modelId(), model.name(), model.description());
        }
    }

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

    public record McpServerSettingRequest(
            @JsonProperty("canonical_name") String canonicalName,
            @JsonProperty("description") String description,
            @JsonProperty("enabled") Boolean enabled,
            @JsonProperty("transport") McpTransport transport,
            @JsonProperty("config") JsonNode config,
            @JsonProperty("resource_version") Long resourceVersion
    ) {}

    public record McpServerPreviewRequest(
            @JsonProperty("coding_agent") String codingAgent,
            @JsonProperty("canonical_name") String canonicalName,
            @JsonProperty("config") JsonNode config
    ) {}

    public record McpServerPreviewResponse(
            @JsonProperty("coding_agent") String codingAgent,
            @JsonProperty("format") String format,
            @JsonProperty("path") String path,
            @JsonProperty("content") String content,
            @JsonProperty("additional_cli_args") List<String> additionalCliArgs
    ) {
        static McpServerPreviewResponse from(McpServerPreviewResult result) {
            return new McpServerPreviewResponse(
                    result.codingAgent(),
                    result.format(),
                    result.path(),
                    result.content(),
                    result.additionalCliArgs()
            );
        }
    }

    public record McpConnectionTestRequest(
            @JsonProperty("canonical_name") String canonicalName,
            @JsonProperty("config") JsonNode config,
            @JsonProperty("server_id") UUID serverId
    ) {}

    public record McpConnectionTestResponse(
            @JsonProperty("status") String status,
            @JsonProperty("mode") String mode,
            @JsonProperty("protocol_version") String protocolVersion,
            @JsonProperty("error_code") String errorCode,
            @JsonProperty("message") String message
    ) {
        static McpConnectionTestResponse from(McpConnectionCheckResult result) {
            return new McpConnectionTestResponse(
                    result.status().name(),
                    result.mode() == null ? null : result.mode().name(),
                    result.protocolVersion(),
                    result.errorCode() == null ? null : result.errorCode().name(),
                    result.message()
            );
        }
    }

    public record McpServerEnabledRequest(
            @JsonProperty("enabled") Boolean enabled,
            @JsonProperty("resource_version") Long resourceVersion
    ) {}

    public record McpServerSettingResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("canonical_name") String canonicalName,
            @JsonProperty("description") String description,
            @JsonProperty("enabled") boolean enabled,
            @JsonProperty("transport") McpTransport transport,
            @JsonProperty("config") JsonNode config,
            @JsonProperty("required_env") List<String> requiredEnv,
            @JsonProperty("created_by") String createdBy,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_by") String updatedBy,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("resource_version") long resourceVersion,
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("scope") String scope,
            @JsonProperty("shadowed") boolean shadowed
    ) {
        static McpServerSettingResponse from(McpServerSettingRecord record) {
            return from(record, false);
        }

        static McpServerSettingResponse from(McpServerSettingRecord record, boolean shadowed) {
            return new McpServerSettingResponse(
                    record.id(),
                    record.canonicalName(),
                    record.description(),
                    record.enabled(),
                    record.transport(),
                    record.config(),
                    record.requiredEnv(),
                    record.createdBy(),
                    record.createdAt(),
                    record.updatedBy(),
                    record.updatedAt(),
                    record.resourceVersion(),
                    record.projectId(),
                    record.projectId() == null ? "GLOBAL" : "PROJECT",
                    shadowed
            );
        }
    }

    public record ApiKeyCreateRequest(
            @JsonProperty("name") String name,
            @JsonProperty("expires_at") Instant expiresAt,
            @JsonProperty("allowed_project_ids") Set<String> allowedProjectIds
    ) {}

    public record ApiKeyProjectsRequest(
            @JsonProperty("allowed_project_ids") Set<String> allowedProjectIds
    ) {}

    public record ApiKeyCreateResponse(
            @JsonProperty("key") ApiKeyResponse key,
            @JsonProperty("api_key") String apiKey
    ) {}

    public record ApiKeyResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("name") String name,
            @JsonProperty("key_prefix") String keyPrefix,
            @JsonProperty("expires_at") Instant expiresAt,
            @JsonProperty("revoked_at") Instant revokedAt,
            @JsonProperty("last_used_at") Instant lastUsedAt,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("created_by") String createdBy,
            @JsonProperty("allowed_project_ids") Set<String> allowedProjectIds,
            @JsonProperty("allowed_projects") List<AllowedProjectResponse> allowedProjects
    ) {
        static ApiKeyResponse from(ApiKeyEntity key, Map<String, AllowedProjectResponse> projectsById) {
            return new ApiKeyResponse(
                    key.getId(),
                    key.getName(),
                    key.getKeyPrefix(),
                    key.getExpiresAt(),
                    key.getRevokedAt(),
                    key.getLastUsedAt(),
                    key.getCreatedAt(),
                    key.getCreatedBy(),
                    key.getAllowedProjectIds(),
                    key.getAllowedProjectIds().stream()
                            .map(projectsById::get)
                            .filter(java.util.Objects::nonNull)
                            .toList()
            );
        }
    }

    public record AllowedProjectResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("name") String name
    ) {}
}
