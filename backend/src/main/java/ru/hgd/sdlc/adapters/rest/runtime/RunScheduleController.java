package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.result.ScheduleTriggerOutcome;
import ru.hgd.sdlc.application.execution.service.RunScheduleService;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class RunScheduleController {
    private final RunScheduleService runScheduleService;
    private final RunScheduleRestMapper mapper;
    private final AuthorizationService authorizationService;

    public RunScheduleController(
            RunScheduleService runScheduleService,
            RunScheduleRestMapper mapper,
            AuthorizationService authorizationService
    ) {
        this.runScheduleService = runScheduleService;
        this.mapper = mapper;
        this.authorizationService = authorizationService;
    }

    @PostMapping("/run-schedules")
    @ResponseStatus(HttpStatus.CREATED)
    public RunScheduleResponse create(
            @RequestBody RunScheduleCreateRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireLaunchFromRunConsole(request.projectId(), user);
        return mapper.toResponse(runScheduleService.create(mapper.toCreateCommand(request), user));
    }

    @GetMapping("/run-schedules")
    public List<RunScheduleResponse> list(
            @RequestParam(required = false) UUID projectId,
            @AuthenticationPrincipal User user
    ) {
        return authorizationService.listAccessibleSchedules(user, projectId).stream()
                .map(mapper::toResponse)
                .toList();
    }

    @PatchMapping("/run-schedules/{scheduleId}")
    public RunScheduleResponse update(
            @PathVariable UUID scheduleId,
            @RequestBody RunScheduleCreateRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireScheduleOperate(scheduleId, user);
        authorizationService.requireLaunchFromRunConsole(request.projectId(), user);
        return mapper.toResponse(runScheduleService.update(scheduleId, mapper.toCreateCommand(request)));
    }

    @PostMapping("/run-schedules/{scheduleId}/pause")
    public RunScheduleResponse pause(@PathVariable UUID scheduleId, @AuthenticationPrincipal User user) {
        authorizationService.requireScheduleOperate(scheduleId, user);
        return mapper.toResponse(runScheduleService.pause(scheduleId));
    }

    @PostMapping("/run-schedules/{scheduleId}/resume")
    public RunScheduleResponse resume(@PathVariable UUID scheduleId, @AuthenticationPrincipal User user) {
        authorizationService.requireScheduleOperate(scheduleId, user);
        return mapper.toResponse(runScheduleService.resume(scheduleId));
    }

    @PostMapping("/run-schedules/{scheduleId}/trigger")
    public RunScheduleResponse triggerNow(@PathVariable UUID scheduleId, @AuthenticationPrincipal User user) {
        authorizationService.requireScheduleOperate(scheduleId, user);
        ScheduleTriggerOutcome outcome = runScheduleService.triggerNow(scheduleId);
        return mapper.toResponse(outcome.schedule(), outcome.result());
    }

    @DeleteMapping("/run-schedules/{scheduleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID scheduleId, @AuthenticationPrincipal User user) {
        authorizationService.requireScheduleOperate(scheduleId, user);
        runScheduleService.delete(scheduleId);
    }

    public record RunScheduleCreateRequest(
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("target_branch") String targetBranch,
            @JsonProperty("flow_canonical_name") String flowCanonicalName,
            @JsonProperty("feature_request") String featureRequest,
            @JsonProperty("ai_session_mode") String aiSessionMode,
            @JsonProperty("publish_mode") String publishMode,
            @JsonProperty("gate_mode") String gateMode,
            @JsonProperty("work_branch") String workBranch,
            @JsonProperty("env") Map<String, Object> env,
            @JsonProperty("outbound_hooks") List<RuntimeController.RunOutboundHookRequest> outboundHooks,
            @JsonProperty("debug_mode") Boolean debugMode,
            @JsonProperty("cron_expr") String cronExpr,
            @JsonProperty("timezone") String timezone,
            @JsonProperty("overlap_strategy") String overlapStrategy,
            @JsonProperty("repository_aliases") List<String> repositoryAliases,
            @JsonProperty("repository_alias_mapping") Map<String, String> repositoryAliasMapping,
            @JsonProperty("flow_repository_alias") String flowRepositoryAlias,
            @JsonProperty("repository_branch_overrides") Map<String, String> repositoryBranchOverrides,
            @JsonProperty("external_gate_bindings") Map<String, String> externalGateBindings
    ) {
    }

    public record RunScheduleResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("flow_canonical_name") String flowCanonicalName,
            @JsonProperty("target_branch") String targetBranch,
            @JsonProperty("feature_request") String featureRequest,
            @JsonProperty("ai_session_mode") String aiSessionMode,
            @JsonProperty("publish_mode") String publishMode,
            @JsonProperty("gate_mode") String gateMode,
            @JsonProperty("work_branch") String workBranch,
            @JsonProperty("env_json") String envJson,
            @JsonProperty("outbound_hooks") List<RuntimeController.RunOutboundHookRequest> outboundHooks,
            @JsonProperty("debug_mode") boolean debugMode,
            @JsonProperty("cron_expr") String cronExpr,
            @JsonProperty("timezone") String timezone,
            @JsonProperty("overlap_strategy") String overlapStrategy,
            @JsonProperty("status") String status,
            @JsonProperty("queue_one_pending") boolean queueOnePending,
            @JsonProperty("last_run_id") UUID lastRunId,
            @JsonProperty("last_run_status") String lastRunStatus,
            @JsonProperty("last_fire_at") Instant lastFireAt,
            @JsonProperty("next_fire_at") Instant nextFireAt,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("resource_version") long resourceVersion,
            @JsonProperty("repository_aliases") List<String> repositoryAliases,
            @JsonProperty("repository_alias_mapping") Map<String, String> repositoryAliasMapping,
            @JsonProperty("flow_repository_alias") String flowRepositoryAlias,
            @JsonProperty("repository_branch_overrides") Map<String, String> repositoryBranchOverrides,
            @JsonProperty("external_gate_bindings") Map<String, String> externalGateBindings,
            @JsonProperty("last_launch_error_code") String lastLaunchErrorCode,
            /** Safe-проекция диагностики последней попытки (null — ошибок не было). */
            @JsonProperty("last_launch_error") Object lastLaunchError,
            /** Достоверный исход ручного trigger (O01): created|failed; null для reads. */
            @JsonProperty("trigger_result") Map<String, Object> triggerResult
    ) {
    }
}
