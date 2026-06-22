package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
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

    public RunScheduleController(
            RunScheduleService runScheduleService,
            RunScheduleRestMapper mapper
    ) {
        this.runScheduleService = runScheduleService;
        this.mapper = mapper;
    }

    @PostMapping("/run-schedules")
    @ResponseStatus(HttpStatus.CREATED)
    public RunScheduleResponse create(
            @RequestBody RunScheduleCreateRequest request,
            @AuthenticationPrincipal User user
    ) {
        return mapper.toResponse(runScheduleService.create(mapper.toCreateCommand(request), user));
    }

    @GetMapping("/run-schedules")
    public List<RunScheduleResponse> list(@RequestParam(required = false) UUID projectId) {
        return runScheduleService.list(projectId).stream()
                .map(mapper::toResponse)
                .toList();
    }

    @PatchMapping("/run-schedules/{scheduleId}")
    public RunScheduleResponse update(
            @PathVariable UUID scheduleId,
            @RequestBody RunScheduleCreateRequest request
    ) {
        return mapper.toResponse(runScheduleService.update(scheduleId, mapper.toCreateCommand(request)));
    }

    @PostMapping("/run-schedules/{scheduleId}/pause")
    public RunScheduleResponse pause(@PathVariable UUID scheduleId) {
        return mapper.toResponse(runScheduleService.pause(scheduleId));
    }

    @PostMapping("/run-schedules/{scheduleId}/resume")
    public RunScheduleResponse resume(@PathVariable UUID scheduleId) {
        return mapper.toResponse(runScheduleService.resume(scheduleId));
    }

    @PostMapping("/run-schedules/{scheduleId}/trigger")
    public RunScheduleResponse triggerNow(@PathVariable UUID scheduleId) {
        return mapper.toResponse(runScheduleService.triggerNow(scheduleId));
    }

    @DeleteMapping("/run-schedules/{scheduleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID scheduleId) {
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
            @JsonProperty("pr_commit_strategy") String prCommitStrategy,
            @JsonProperty("env") Map<String, Object> env,
            @JsonProperty("outbound_hooks") List<RuntimeController.RunOutboundHookRequest> outboundHooks,
            @JsonProperty("debug_mode") Boolean debugMode,
            @JsonProperty("cron_expr") String cronExpr,
            @JsonProperty("timezone") String timezone,
            @JsonProperty("overlap_strategy") String overlapStrategy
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
            @JsonProperty("pr_commit_strategy") String prCommitStrategy,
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
            @JsonProperty("resource_version") long resourceVersion
    ) {
    }
}
