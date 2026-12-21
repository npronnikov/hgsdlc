package ru.hgd.sdlc.adapters.rest.project;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import com.fasterxml.jackson.annotation.JsonProperty;

import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.project.ProjectCommitSettingsService;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.project.ProjectRulesTemplateService;
import ru.hgd.sdlc.application.project.port.in.ProjectCommandUseCase;
import ru.hgd.sdlc.application.project.port.in.ProjectQueryUseCase;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.project.GateCommitIdentityMode;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/projects")
public class ProjectController {
    private final ProjectQueryUseCase projectQueryUseCase;
    private final ProjectCommandUseCase projectCommandUseCase;
    private final ProjectPublicationTemplateService publicationTemplateService;
    private final ProjectCommitSettingsService commitSettingsService;
    private final ProjectRestMapper mapper;
    private final AuthorizationService authorizationService;
    private final ProjectAccess projectAccess;
    private final ProjectRulesTemplateService projectRulesTemplateService;

    public ProjectController(
            ProjectQueryUseCase projectQueryUseCase,
            ProjectCommandUseCase projectCommandUseCase,
            ProjectPublicationTemplateService publicationTemplateService,
            ProjectCommitSettingsService commitSettingsService,
            ProjectRestMapper mapper,
            AuthorizationService authorizationService,
            ProjectAccess projectAccess,
            ProjectRulesTemplateService projectRulesTemplateService
    ) {
        this.projectQueryUseCase = projectQueryUseCase;
        this.projectCommandUseCase = projectCommandUseCase;
        this.publicationTemplateService = publicationTemplateService;
        this.commitSettingsService = commitSettingsService;
        this.mapper = mapper;
        this.authorizationService = authorizationService;
        this.projectAccess = projectAccess;
        this.projectRulesTemplateService = projectRulesTemplateService;
    }

    @GetMapping
    public List<ProjectSummaryResponse> list(@AuthenticationPrincipal User user) {
        return projectAccess.listAccessibleProjects(user).stream()
                .map(mapper::toProjectSummaryResponse)
                .toList();
    }

    @PostMapping
    public ProjectResponse create(@RequestBody ProjectCreateRequest request, @AuthenticationPrincipal User user) {
        UUID resolvedTeamId = projectAccess.resolveProjectTeamIdForCreate(user, request == null ? null : request.teamId());
        ProjectCreateRequest effectiveRequest = request == null
                ? null
                : new ProjectCreateRequest(
                        request.name(),
                        request.description(),
                        resolvedTeamId,
                        request.scmProviderId(),
                        request.repositories()
                );
        return mapper.toProjectResponse(projectCommandUseCase.create(mapper.toCreateProjectCommand(effectiveRequest)));
    }

    @GetMapping("/{projectId}")
    public ProjectResponse get(@PathVariable UUID projectId, @AuthenticationPrincipal User user) {
        Project project = projectAccess.requireProjectView(projectId, user);
        return mapper.toProjectResponse(project);
    }

    @GetMapping("/{projectId}/rules")
    public ProjectRestMapper.ProjectRulesResponse getRules(
            @PathVariable UUID projectId,
            @AuthenticationPrincipal User user
    ) {
        projectAccess.requireProjectRulesEdit(projectId, user);
        return mapper.toProjectRulesResponse(projectQueryUseCase.get(mapper.toGetProjectQuery(projectId)));
    }

    @GetMapping("/{projectId}/rules/templates/{provider}")
    public ProjectRulesTemplateResponse getRulesTemplate(
            @PathVariable UUID projectId,
            @PathVariable String provider,
            @AuthenticationPrincipal User user
    ) {
        projectAccess.requireProjectRulesEdit(projectId, user);
        SkillProvider parsed;
        try {
            parsed = SkillProvider.from(provider);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unsupported provider: " + provider);
        }
        return ProjectRulesTemplateResponse.from(projectRulesTemplateService.loadTemplate(parsed.name()));
    }

    @PatchMapping("/{projectId}")
    public ProjectResponse update(
            @PathVariable UUID projectId,
            @RequestBody ProjectUpdateRequest request,
            @AuthenticationPrincipal User user
    ) {
        Project project = projectAccess.requireProjectEdit(projectId, user);
        if (request != null
                && request.teamId() != null
                && !request.teamId().equals(project.getTeamId())
                && !user.hasGlobalRole(GlobalRole.ADMIN)) {
            throw new ForbiddenException("Only ADMIN can change project team", "ADMIN");
        }
        return mapper.toProjectResponse(projectCommandUseCase.update(mapper.toUpdateProjectCommand(projectId, request)));
    }

    @PatchMapping("/{projectId}/rules")
    public ProjectRestMapper.ProjectRulesResponse updateRules(
            @PathVariable UUID projectId,
            @RequestBody ProjectRulesUpdateRequest request,
            @AuthenticationPrincipal User user
    ) {
        projectAccess.requireProjectRulesEdit(projectId, user);
        return mapper.toProjectRulesResponse(
                projectCommandUseCase.updateRules(mapper.toUpdateProjectRulesCommand(projectId, request))
        );
    }

    @PostMapping("/{projectId}/archive")
    public ProjectResponse archive(@PathVariable UUID projectId, @AuthenticationPrincipal User user) {
        projectAccess.requireProjectArchive(projectId, user);
        return mapper.toProjectResponse(projectCommandUseCase.archive(mapper.toArchiveProjectCommand(projectId)));
    }

    @PostMapping("/{projectId}/restore")
    public ProjectResponse restore(@PathVariable UUID projectId, @AuthenticationPrincipal User user) {
        projectAccess.requireProjectArchive(projectId, user);
        return mapper.toProjectResponse(projectCommandUseCase.restore(mapper.toRestoreProjectCommand(projectId)));
    }

    @DeleteMapping("/{projectId}")
    public ResponseEntity<Void> delete(@PathVariable UUID projectId, @AuthenticationPrincipal User user) {
        projectAccess.requireProjectArchive(projectId, user);
        projectCommandUseCase.delete(mapper.toDeleteProjectCommand(projectId));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{projectId}/publication-templates")
    public ProjectPublicationTemplatesResponse getPublicationTemplates(
            @PathVariable UUID projectId,
            @AuthenticationPrincipal User user
    ) {
        projectAccess.requireProjectView(projectId, user);
        return ProjectPublicationTemplatesResponse.from(publicationTemplateService.getTemplates(projectId));
    }

    @PutMapping("/{projectId}/publication-templates")
    public ProjectPublicationTemplatesResponse updatePublicationTemplates(
            @PathVariable UUID projectId,
            @RequestBody ProjectPublicationTemplatesRequest request,
            @AuthenticationPrincipal User user
    ) {
        projectAccess.requireProjectPublicationTemplateEdit(projectId, user);
        return ProjectPublicationTemplatesResponse.from(publicationTemplateService.updateTemplates(
                projectId,
                request == null ? null : request.toCommand()
        ));
    }

    @DeleteMapping("/{projectId}/publication-templates")
    public ProjectPublicationTemplatesResponse resetPublicationTemplates(
            @PathVariable UUID projectId,
            @AuthenticationPrincipal User user
    ) {
        projectAccess.requireProjectPublicationTemplateEdit(projectId, user);
        return ProjectPublicationTemplatesResponse.from(publicationTemplateService.resetTemplates(projectId));
    }

    @GetMapping("/{projectId}/commit-settings")
    public ProjectCommitSettingsResponse getCommitSettings(
            @PathVariable UUID projectId,
            @AuthenticationPrincipal User user
    ) {
        projectAccess.requireProjectView(projectId, user);
        return ProjectCommitSettingsResponse.from(commitSettingsService.get(projectId));
    }

    @PatchMapping("/{projectId}/commit-settings")
    public ProjectCommitSettingsResponse updateCommitSettings(
            @PathVariable UUID projectId,
            @RequestBody ProjectCommitSettingsRequest request,
            @AuthenticationPrincipal User user
    ) {
        projectAccess.requireProjectPublicationTemplateEdit(projectId, user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        return ProjectCommitSettingsResponse.from(commitSettingsService.update(
                projectId, request.parsedMode(), request.resourceVersion()));
    }

    @GetMapping("/{projectId}/runs")
    public List<RunSummaryResponse> runs(
            @PathVariable UUID projectId,
            @AuthenticationPrincipal User user,
            @RequestParam(name = "limit", defaultValue = "10") int limit
    ) {
        projectAccess.requireProjectView(projectId, user);
        return authorizationService.listAccessibleRunViewsByProject(projectId, user, limit).stream()
                .map((run) -> new RunSummaryResponse(
                        run.id(),
                        run.status().name().toLowerCase(),
                        run.flowCanonicalName(),
                        run.createdAt()
                ))
                .toList();
    }

    public record ProjectPublicationTemplatesRequest(
            @JsonProperty("publish_commit_message_template") String publishCommitMessageTemplate,
            @JsonProperty("publish_pr_title_template") String publishPrTitleTemplate,
            @JsonProperty("publish_pr_body_template") String publishPrBodyTemplate,
            @JsonProperty("human_approval_commit_message_template") String humanApprovalCommitMessageTemplate,
            @JsonProperty("takeover_snapshot_commit_message_template") String takeoverSnapshotCommitMessageTemplate,
            @JsonProperty("failure_snapshot_commit_message_template") String failureSnapshotCommitMessageTemplate
    ) {
        ProjectPublicationTemplateService.UpdateCommand toCommand() {
            return new ProjectPublicationTemplateService.UpdateCommand(
                    publishCommitMessageTemplate,
                    publishPrTitleTemplate,
                    publishPrBodyTemplate,
                    humanApprovalCommitMessageTemplate,
                    takeoverSnapshotCommitMessageTemplate,
                    failureSnapshotCommitMessageTemplate
            );
        }
    }

    public record ProjectCommitSettingsRequest(
            @JsonProperty("gate_commit_identity_mode") String gateCommitIdentityMode,
            @JsonProperty("resource_version") Long resourceVersion
    ) {
        GateCommitIdentityMode parsedMode() {
            if (gateCommitIdentityMode == null) {
                throw new ValidationException("gate_commit_identity_mode is required");
            }
            return switch (gateCommitIdentityMode) {
                case "technical" -> GateCommitIdentityMode.TECHNICAL;
                case "platform_user" -> GateCommitIdentityMode.PLATFORM_USER;
                default -> throw new ValidationException("Unsupported gate_commit_identity_mode: " + gateCommitIdentityMode);
            };
        }
    }

    public record ProjectCommitSettingsResponse(
            @JsonProperty("gate_commit_identity_mode") String gateCommitIdentityMode,
            @JsonProperty("resource_version") long resourceVersion
    ) {
        static ProjectCommitSettingsResponse from(ProjectCommitSettingsService.Result result) {
            String mode = switch (result.mode()) {
                case TECHNICAL -> "technical";
                case PLATFORM_USER -> "platform_user";
            };
            return new ProjectCommitSettingsResponse(mode, result.resourceVersion());
        }
    }

    public record ProjectPublicationTemplatesResponse(
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("publish_commit_message_template") String publishCommitMessageTemplate,
            @JsonProperty("publish_pr_title_template") String publishPrTitleTemplate,
            @JsonProperty("publish_pr_body_template") String publishPrBodyTemplate,
            @JsonProperty("human_approval_commit_message_template") String humanApprovalCommitMessageTemplate,
            @JsonProperty("takeover_snapshot_commit_message_template") String takeoverSnapshotCommitMessageTemplate,
            @JsonProperty("failure_snapshot_commit_message_template") String failureSnapshotCommitMessageTemplate,
            @JsonProperty("publish_commit_message_is_default") boolean publishCommitMessageIsDefault,
            @JsonProperty("publish_pr_title_is_default") boolean publishPrTitleIsDefault,
            @JsonProperty("publish_pr_body_is_default") boolean publishPrBodyIsDefault,
            @JsonProperty("human_approval_commit_message_is_default") boolean humanApprovalCommitMessageIsDefault,
            @JsonProperty("takeover_snapshot_commit_message_is_default") boolean takeoverSnapshotCommitMessageIsDefault,
            @JsonProperty("failure_snapshot_commit_message_is_default") boolean failureSnapshotCommitMessageIsDefault
    ) {
        static ProjectPublicationTemplatesResponse from(ProjectPublicationTemplatesResult result) {
            return new ProjectPublicationTemplatesResponse(
                    result.projectId(),
                    result.publishCommitMessageTemplate(),
                    result.publishPrTitleTemplate(),
                    result.publishPrBodyTemplate(),
                    result.humanApprovalCommitMessageTemplate(),
                    result.takeoverSnapshotCommitMessageTemplate(),
                    result.failureSnapshotCommitMessageTemplate(),
                    result.publishCommitMessageIsDefault(),
                    result.publishPrTitleIsDefault(),
                    result.publishPrBodyIsDefault(),
                    result.humanApprovalCommitMessageIsDefault(),
                    result.takeoverSnapshotCommitMessageIsDefault(),
                    result.failureSnapshotCommitMessageIsDefault()
            );
        }
    }


}
