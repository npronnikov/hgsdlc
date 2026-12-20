package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;


import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.scheduling.SchedulerDeliveryAttempt;
import ru.hgd.sdlc.application.scheduling.SchedulerExecution;
import ru.hgd.sdlc.application.scheduling.SchedulerExecutionState;
import ru.hgd.sdlc.application.scheduling.SchedulerHistoryQueries;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerDiagnosticsQuery;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.serverstate.service.WorkerLiveObservability;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.port.in.SettingsCommandUseCase;
import ru.hgd.sdlc.application.settings.port.in.SettingsQueryUseCase;
import ru.hgd.sdlc.application.settings.query.GetRuntimeAgentCommandQuery;
import ru.hgd.sdlc.application.settings.query.GetRuntimeSettingsQuery;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.serverstate.SystemJobSchedule;
import ru.hgd.sdlc.domain.serverstate.WorkerObservation;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/api/settings")
public class SettingsController {

    private final SettingsQueryUseCase settingsQueryUseCase;
    private final SettingsCommandUseCase settingsCommandUseCase;
    private final SettingsRestMapper mapper;
    private final AuthorizationService authorizationService;
    private final JobRegistry jobRegistry;
    private final WorkerLiveObservability workerLive;
    private final Optional<SchedulerDiagnosticsQuery> scheduler;
    private final Optional<SchedulerHistoryQueries> schedulerHistory;

    public SettingsController(SettingsQueryUseCase settingsQueryUseCase, SettingsCommandUseCase settingsCommandUseCase,
            SettingsRestMapper mapper, AuthorizationService authorizationService, JobRegistry jobRegistry,
            WorkerLiveObservability workerLive, Optional<SchedulerDiagnosticsQuery> scheduler,
            Optional<SchedulerHistoryQueries> schedulerHistory) {
        this.settingsQueryUseCase = settingsQueryUseCase;
        this.settingsCommandUseCase = settingsCommandUseCase;
        this.mapper = mapper;
        this.authorizationService = authorizationService;
        this.jobRegistry = jobRegistry;
        this.workerLive = workerLive;
        this.scheduler = scheduler;
        this.schedulerHistory = schedulerHistory;
    }

    @GetMapping("/runtime")
    public RuntimeSettingsResponse getRuntimeSettings(@AuthenticationPrincipal User user) {
        authorizationService.requireSettingsView(user);
        SettingsService.RuntimeSettings settings = settingsQueryUseCase.getRuntimeSettings(new GetRuntimeSettingsQuery());
        return mapper.toRuntimeSettingsResponse(settings);
    }

    @GetMapping("/jobs")
    public JobSchedulesResponse getJobSchedules(@AuthenticationPrincipal User user,
            @RequestParam(name = "worker_id", required = false) String workerId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        authorizationService.requireSettingsView(user);
        var local = jobRegistry.schedules();
        var embedded = scheduler.map(SchedulerDiagnosticsQuery::snapshot).orElse(null);
        WorkerObservation<List<SystemJobSchedule>> worker = null;
        if (workerId != null) {
            try {
                worker = workerLive.jobs(workerId, authorization);
            } catch (RunWorkerUnavailableException unavailable) {
                // The shared Scheduler store and local timers are still observable while a worker is offline.
            }
        }
        return new JobSchedulesResponse(local, worker, embedded);
    }

    public record JobSchedulesResponse(List<SystemJobSchedule> local,
            WorkerObservation<List<SystemJobSchedule>> worker,
            @JsonInclude(JsonInclude.Include.NON_NULL) SchedulerDiagnosticsQuery.Snapshot scheduler) {}

    @GetMapping("/jobs/history")
    public JobHistoryPage<SchedulerExecution> getJobHistory(@AuthenticationPrincipal User user,
            @RequestParam(name = "job_name", required = false) String jobName,
            @RequestParam(name = "worker_id", required = false) String workerId,
            @RequestParam(required = false) String state,
            @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "25") int limit) {
        authorizationService.requireSettingsView(user);
        validateHistoryPage(offset, limit);
        SchedulerHistoryQueries.Filter filter;
        try {
            if (workerId != null && (workerId.isBlank() || workerId.length() > 160)) {
                throw new IllegalArgumentException("Invalid scheduler worker ID");
            }
            filter = new SchedulerHistoryQueries.Filter(jobName == null ? null : SchedulerJobName.of(jobName),
                    workerId, state == null ? null : SchedulerExecutionState.valueOf(state.toUpperCase(Locale.ROOT)),
                    offset, limit + 1);
        } catch (IllegalArgumentException invalid) {
            throw new ValidationException("Invalid scheduler history filter");
        }
        return schedulerHistory.filter(ignored -> scheduler.isPresent())
                .map(history -> JobHistoryPage.from(history.executions(filter), offset, limit))
                .orElseGet(() -> JobHistoryPage.disabled(offset, limit));
    }

    @GetMapping("/jobs/history/{invocationId}/deliveries")
    public JobHistoryPage<SchedulerDeliveryAttempt> getJobDeliveries(@AuthenticationPrincipal User user,
            @PathVariable UUID invocationId,
            @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "25") int limit) {
        authorizationService.requireSettingsView(user);
        validateHistoryPage(offset, limit);
        return schedulerHistory.filter(ignored -> scheduler.isPresent())
                .map(history -> JobHistoryPage.from(history.deliveries(invocationId, offset, limit + 1), offset, limit))
                .orElseGet(() -> JobHistoryPage.disabled(offset, limit));
    }

    private static void validateHistoryPage(int offset, int limit) {
        if (offset < 0 || offset > 1_000_000 || limit < 1 || limit > 100) {
            throw new ValidationException("Invalid scheduler history page");
        }
    }

    public record JobHistoryPage<T>(boolean enabled, int offset, int limit, boolean hasMore, List<T> entries) {
        private static <T> JobHistoryPage<T> from(List<T> fetched, int offset, int limit) {
            return new JobHistoryPage<>(true, offset, limit, fetched.size() > limit,
                    List.copyOf(fetched.subList(0, Math.min(limit, fetched.size()))));
        }

        private static <T> JobHistoryPage<T> disabled(int offset, int limit) {
            return new JobHistoryPage<>(false, offset, limit, false, List.of());
        }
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

    // ---- Request / Response types ----

    @JsonIgnoreProperties({"acp_idle_timeout_seconds", "acp_gate_idle_timeout_seconds"})
    public record RuntimeSettingsRequest(
            @JsonProperty("workspace_root") String workspaceRoot,
            @JsonProperty("coding_agent") String codingAgent,
            @JsonProperty("default_coding_model") String defaultCodingModel,
            @JsonProperty("ai_timeout_seconds") Integer aiTimeoutSeconds,
            @JsonProperty("acp_max_live_processes") Integer acpMaxLiveProcesses,
            @JsonProperty("assistant_max_sessions") Integer assistantMaxSessions,
            @JsonProperty("benchmark_max_sessions") Integer benchmarkMaxSessions,
            @JsonProperty("assistant_chars_per_token") Integer assistantCharsPerToken,
            @JsonProperty("assistant_staleness_margin_tokens") Integer assistantStalenessMarginTokens,
            @JsonProperty("assistant_turn_timeout_seconds") Integer assistantTurnTimeoutSeconds,
            @Deprecated @JsonProperty("disk_min_free_gb") Integer diskMinFreeGb,
            @JsonProperty("workspace_retention_days_terminal") Integer workspaceRetentionDaysTerminal,
            @Deprecated @JsonProperty("workspace_retention_days_active") Integer workspaceRetentionDaysActive,
            @JsonProperty("workspace_cleanup_cron") String workspaceCleanupCron,
            @JsonProperty("server_metric_interval_seconds") Integer serverMetricIntervalSeconds,
            @JsonProperty("server_metric_retention_days") Integer serverMetricRetentionDays,
            @JsonProperty("scheduler_history_retention_days")
            @JsonDeserialize(using = RetentionDaysDeserializer.class) Integer schedulerHistoryRetentionDays,
            @JsonProperty("assistant_chat_retention_days")
            @JsonDeserialize(using = RetentionDaysDeserializer.class) Integer assistantChatRetentionDays,
            @JsonProperty("allow_parallel_runs") Boolean allowParallelRuns,
            @JsonProperty("run_events_enabled") Boolean runEventsEnabled,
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
            @JsonProperty("acp_max_live_processes") int acpMaxLiveProcesses,
            @JsonProperty("assistant_max_sessions") int assistantMaxSessions,
            @JsonProperty("benchmark_max_sessions") int benchmarkMaxSessions,
            @JsonProperty("assistant_chars_per_token") int assistantCharsPerToken,
            @JsonProperty("assistant_staleness_margin_tokens") int assistantStalenessMarginTokens,
            @JsonProperty("assistant_turn_timeout_seconds") int assistantTurnTimeoutSeconds,
            @Deprecated @JsonProperty("disk_min_free_gb") int diskMinFreeGb,
            @JsonProperty("workspace_retention_days_terminal") int workspaceRetentionDaysTerminal,
            @Deprecated @JsonProperty("workspace_retention_days_active") int workspaceRetentionDaysActive,
            @JsonProperty("workspace_cleanup_cron") String workspaceCleanupCron,
            @JsonProperty("server_metric_interval_seconds") int serverMetricIntervalSeconds,
            @JsonProperty("server_metric_retention_days") int serverMetricRetentionDays,
            @JsonProperty("scheduler_history_retention_days") int schedulerHistoryRetentionDays,
            @JsonProperty("assistant_chat_retention_days") int assistantChatRetentionDays,
            @JsonProperty("allow_parallel_runs") boolean allowParallelRuns,
            @JsonProperty("run_events_enabled") boolean runEventsEnabled,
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
}
