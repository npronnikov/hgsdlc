package ru.hgd.sdlc.adapters.rest.project;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.ExecutionListUseCase;
import ru.hgd.sdlc.application.project.ProjectRulesTemplateService;
import ru.hgd.sdlc.application.project.port.in.ProjectAutonomyQueryUseCase;
import ru.hgd.sdlc.application.project.port.in.ProjectCommandUseCase;
import ru.hgd.sdlc.application.project.port.in.ProjectQueryUseCase;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/projects")
public class ProjectController {
    private final ProjectQueryUseCase projectQueryUseCase;
    private final ProjectAutonomyQueryUseCase projectAutonomyQueryUseCase;
    private final ProjectCommandUseCase projectCommandUseCase;
    private final ExecutionListUseCase executionListUseCase;
    private final ProjectRestMapper mapper;
    private final AuthorizationService authorizationService;
    private final ProjectRulesTemplateService projectRulesTemplateService;

    public ProjectController(
            ProjectQueryUseCase projectQueryUseCase,
            ProjectAutonomyQueryUseCase projectAutonomyQueryUseCase,
            ProjectCommandUseCase projectCommandUseCase,
            ExecutionListUseCase executionListUseCase,
            ProjectRestMapper mapper,
            AuthorizationService authorizationService,
            ProjectRulesTemplateService projectRulesTemplateService
    ) {
        this.projectQueryUseCase = projectQueryUseCase;
        this.projectAutonomyQueryUseCase = projectAutonomyQueryUseCase;
        this.projectCommandUseCase = projectCommandUseCase;
        this.executionListUseCase = executionListUseCase;
        this.mapper = mapper;
        this.authorizationService = authorizationService;
        this.projectRulesTemplateService = projectRulesTemplateService;
    }

    @GetMapping
    public List<ProjectSummaryResponse> list(@AuthenticationPrincipal User user) {
        return authorizationService.listAccessibleProjects(user).stream()
                .map(mapper::toProjectSummaryResponse)
                .toList();
    }

    @PostMapping
    public ProjectResponse create(@RequestBody ProjectCreateRequest request, @AuthenticationPrincipal User user) {
        UUID resolvedTeamId = authorizationService.resolveProjectTeamIdForCreate(user, request == null ? null : request.teamId());
        ProjectCreateRequest effectiveRequest = request == null
                ? null
                : new ProjectCreateRequest(request.name(), request.description(), request.repoUrl(), request.defaultBranch(), resolvedTeamId);
        return mapper.toProjectResponse(projectCommandUseCase.create(mapper.toCreateProjectCommand(effectiveRequest)));
    }

    @GetMapping("/{projectId}")
    public ProjectResponse get(@PathVariable UUID projectId, @AuthenticationPrincipal User user) {
        Project project = authorizationService.requireProjectView(projectId, user);
        return mapper.toProjectResponse(project);
    }

    @GetMapping("/{projectId}/rules")
    public ProjectRestMapper.ProjectRulesResponse getRules(
            @PathVariable UUID projectId,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireProjectRulesEdit(projectId, user);
        return mapper.toProjectRulesResponse(projectQueryUseCase.get(mapper.toGetProjectQuery(projectId)));
    }

    @GetMapping("/{projectId}/rules/templates/{provider}")
    public ProjectRulesTemplateResponse getRulesTemplate(
            @PathVariable UUID projectId,
            @PathVariable String provider,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireProjectRulesEdit(projectId, user);
        SkillProvider parsed;
        try {
            parsed = SkillProvider.from(provider);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unsupported provider: " + provider);
        }
        return ProjectRulesTemplateResponse.from(projectRulesTemplateService.loadTemplate(parsed));
    }

    @PatchMapping("/{projectId}")
    public ProjectResponse update(
            @PathVariable UUID projectId,
            @RequestBody ProjectUpdateRequest request,
            @AuthenticationPrincipal User user
    ) {
        Project project = authorizationService.requireProjectEdit(projectId, user);
        if (request != null
                && request.teamId() != null
                && !request.teamId().equals(project.getTeamId())
                && !user.hasGlobalRole(GlobalRole.ADMIN)) {
            throw new ForbiddenException("Only ADMIN can change project team");
        }
        return mapper.toProjectResponse(projectCommandUseCase.update(mapper.toUpdateProjectCommand(projectId, request)));
    }

    @PatchMapping("/{projectId}/rules")
    public ProjectRestMapper.ProjectRulesResponse updateRules(
            @PathVariable UUID projectId,
            @RequestBody ProjectRulesUpdateRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireProjectRulesEdit(projectId, user);
        return mapper.toProjectRulesResponse(
                projectCommandUseCase.updateRules(mapper.toUpdateProjectRulesCommand(projectId, request))
        );
    }

    @PostMapping("/{projectId}/archive")
    public ProjectResponse archive(@PathVariable UUID projectId, @AuthenticationPrincipal User user) {
        authorizationService.requireProjectArchive(projectId, user);
        return mapper.toProjectResponse(projectCommandUseCase.archive(mapper.toArchiveProjectCommand(projectId)));
    }

    @DeleteMapping("/{projectId}")
    public ResponseEntity<Void> delete(@PathVariable UUID projectId, @AuthenticationPrincipal User user) {
        authorizationService.requireProjectArchive(projectId, user);
        projectCommandUseCase.delete(mapper.toDeleteProjectCommand(projectId));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{projectId}/runs")
    public List<RunSummaryResponse> runs(
            @PathVariable UUID projectId,
            @AuthenticationPrincipal User user,
            @RequestParam(name = "limit", defaultValue = "10") int limit
    ) {
        authorizationService.requireProjectView(projectId, user);
        return authorizationService.listAccessibleRunsByProject(projectId, user, limit).stream()
                .map((run) -> new RunSummaryResponse(
                        run.getId(),
                        run.getStatus().name().toLowerCase(),
                        run.getFlowCanonicalName(),
                        run.getCreatedAt()
                ))
                .toList();
    }

    @GetMapping("/{projectId}/autonomy")
    public ProjectAutonomyResponse autonomy(
            @PathVariable UUID projectId,
            @AuthenticationPrincipal User user,
            @RequestParam(name = "period", defaultValue = "30d") String period
    ) {
        authorizationService.requireProjectView(projectId, user);
        return mapper.toProjectAutonomyResponse(
                projectAutonomyQueryUseCase.getAutonomy(mapper.toGetProjectAutonomyQuery(projectId, period))
        );
    }

    public record ProjectAutonomyResponse(
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("period") AutonomyPeriodResponse period,
            @JsonProperty("summary") AutonomySummaryResponse summary,
            @JsonProperty("flows") List<AutonomyFlowRowResponse> flows
    ) {
    }

    public record AutonomyPeriodResponse(
            @JsonProperty("key") String key,
            @JsonProperty("label") String label,
            @JsonProperty("timezone") String timezone,
            @JsonProperty("bucket_mode") String bucketMode,
            @JsonProperty("current_from") Instant currentFrom,
            @JsonProperty("current_to") Instant currentTo,
            @JsonProperty("previous_from") Instant previousFrom,
            @JsonProperty("previous_to") Instant previousTo
    ) {
    }

    public record AutonomySummaryResponse(
            @JsonProperty("successful_runs_current") long successfulRunsCurrent,
            @JsonProperty("successful_runs_previous") long successfulRunsPrevious,
            @JsonProperty("delta_successful_runs") long deltaSuccessfulRuns,
            @JsonProperty("successful_runs_with_gates_bypassed_current") long successfulRunsWithGatesBypassedCurrent,
            @JsonProperty("successful_runs_with_gates_bypassed_previous") long successfulRunsWithGatesBypassedPrevious,
            @JsonProperty("delta_successful_runs_with_gates_bypassed") long deltaSuccessfulRunsWithGatesBypassed,
            @JsonProperty("weighted_structural_autonomy_index_pct") long weightedStructuralAutonomyIndexPct,
            @JsonProperty("delta_weighted_structural_autonomy_index_pp") long deltaWeightedStructuralAutonomyIndexPp,
            @JsonProperty("avg_input_gate_instances_per_successful_run") double avgInputGateInstancesPerSuccessfulRun,
            @JsonProperty("delta_avg_input_gate_instances_per_successful_run") double deltaAvgInputGateInstancesPerSuccessfulRun,
            @JsonProperty("avg_approval_gate_instances_per_successful_run") double avgApprovalGateInstancesPerSuccessfulRun,
            @JsonProperty("delta_avg_approval_gate_instances_per_successful_run") double deltaAvgApprovalGateInstancesPerSuccessfulRun,
            @JsonProperty("avg_input_gate_wait_minutes_per_successful_run") double avgInputGateWaitMinutesPerSuccessfulRun,
            @JsonProperty("delta_avg_input_gate_wait_minutes_per_successful_run") double deltaAvgInputGateWaitMinutesPerSuccessfulRun,
            @JsonProperty("avg_approval_gate_wait_minutes_per_successful_run") double avgApprovalGateWaitMinutesPerSuccessfulRun,
            @JsonProperty("delta_avg_approval_gate_wait_minutes_per_successful_run") double deltaAvgApprovalGateWaitMinutesPerSuccessfulRun,
            @JsonProperty("input_gate_wait_minutes_total") long inputGateWaitMinutesTotal,
            @JsonProperty("approval_gate_wait_minutes_total") long approvalGateWaitMinutesTotal,
            @JsonProperty("rework_requested_count") long reworkRequestedCount,
            @JsonProperty("delta_rework_requested_count") long deltaReworkRequestedCount
    ) {
    }

    public record AutonomyFlowRowResponse(
            @JsonProperty("flow_canonical_name") String flowCanonicalName,
            @JsonProperty("row_status") String rowStatus,
            @JsonProperty("successful_runs_current") long successfulRunsCurrent,
            @JsonProperty("successful_runs_previous") long successfulRunsPrevious,
            @JsonProperty("delta_successful_runs") long deltaSuccessfulRuns,
            @JsonProperty("structural") AutonomyStructuralResponse structural,
            @JsonProperty("actual") AutonomyActualResponse actual,
            @JsonProperty("wait_time") AutonomyWaitTimeResponse waitTime,
            @JsonProperty("rework") AutonomyReworkResponse rework
    ) {
    }

    public record AutonomyStructuralResponse(
            @JsonProperty("nodes_avg") double nodesAvg,
            @JsonProperty("input_gates_avg") double inputGatesAvg,
            @JsonProperty("approval_gates_avg") double approvalGatesAvg,
            @JsonProperty("autonomy_index_pct_avg") long autonomyIndexPctAvg,
            @JsonProperty("delta_autonomy_index_pp") long deltaAutonomyIndexPp
    ) {
    }

    public record AutonomyActualResponse(
            @JsonProperty("avg_input_gate_instances_per_successful_run") double avgInputGateInstancesPerSuccessfulRun,
            @JsonProperty("delta_avg_input_gate_instances_per_successful_run") double deltaAvgInputGateInstancesPerSuccessfulRun,
            @JsonProperty("avg_approval_gate_instances_per_successful_run") double avgApprovalGateInstancesPerSuccessfulRun,
            @JsonProperty("delta_avg_approval_gate_instances_per_successful_run") double deltaAvgApprovalGateInstancesPerSuccessfulRun
    ) {
    }

    public record AutonomyWaitTimeResponse(
            @JsonProperty("input_gate_wait_minutes_total") long inputGateWaitMinutesTotal,
            @JsonProperty("approval_gate_wait_minutes_total") long approvalGateWaitMinutesTotal,
            @JsonProperty("avg_input_gate_wait_minutes_per_successful_run") double avgInputGateWaitMinutesPerSuccessfulRun,
            @JsonProperty("delta_avg_input_gate_wait_minutes_per_successful_run") double deltaAvgInputGateWaitMinutesPerSuccessfulRun,
            @JsonProperty("avg_approval_gate_wait_minutes_per_successful_run") double avgApprovalGateWaitMinutesPerSuccessfulRun,
            @JsonProperty("delta_avg_approval_gate_wait_minutes_per_successful_run") double deltaAvgApprovalGateWaitMinutesPerSuccessfulRun
    ) {
    }

    public record AutonomyReworkResponse(
            @JsonProperty("rework_requested_count") long reworkRequestedCount,
            @JsonProperty("delta_rework_requested_count") long deltaReworkRequestedCount
    ) {
    }
}
