package ru.hgd.sdlc.adapters.rest.project;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import com.fasterxml.jackson.annotation.JsonProperty;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.ExecutionListUseCase;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.project.ProjectRulesTemplateService;
import ru.hgd.sdlc.application.project.port.in.ProjectCommandUseCase;
import ru.hgd.sdlc.application.project.port.in.ProjectQueryUseCase;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/projects")
@RequiredArgsConstructor 
public class ProjectController {
    private final ProjectQueryUseCase projectQueryUseCase;
    private final ProjectCommandUseCase projectCommandUseCase;
    private final ProjectPublicationTemplateService publicationTemplateService;
    private final ProjectRestMapper mapper;
    private final AuthorizationService authorizationService;
    private final ProjectRulesTemplateService projectRulesTemplateService;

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

    @GetMapping("/{projectId}/publication-templates")
    public ProjectPublicationTemplatesResponse getPublicationTemplates(
            @PathVariable UUID projectId,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireProjectView(projectId, user);
        return ProjectPublicationTemplatesResponse.from(publicationTemplateService.getTemplates(projectId));
    }

    @PutMapping("/{projectId}/publication-templates")
    public ProjectPublicationTemplatesResponse updatePublicationTemplates(
            @PathVariable UUID projectId,
            @RequestBody ProjectPublicationTemplatesRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireProjectPublicationTemplateEdit(projectId, user);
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
        authorizationService.requireProjectPublicationTemplateEdit(projectId, user);
        return ProjectPublicationTemplatesResponse.from(publicationTemplateService.resetTemplates(projectId));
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

    public record ProjectPublicationTemplatesRequest(
            @JsonProperty("publish_commit_message_template") String publishCommitMessageTemplate,
            @JsonProperty("publish_pr_title_template") String publishPrTitleTemplate,
            @JsonProperty("publish_pr_body_template") String publishPrBodyTemplate,
            @JsonProperty("human_approval_commit_message_template") String humanApprovalCommitMessageTemplate,
            @JsonProperty("takeover_snapshot_commit_message_template") String takeoverSnapshotCommitMessageTemplate
    ) {
        ProjectPublicationTemplateService.UpdateCommand toCommand() {
            return new ProjectPublicationTemplateService.UpdateCommand(
                    publishCommitMessageTemplate,
                    publishPrTitleTemplate,
                    publishPrBodyTemplate,
                    humanApprovalCommitMessageTemplate,
                    takeoverSnapshotCommitMessageTemplate
            );
        }
    }

    public record ProjectPublicationTemplatesResponse(
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("publish_commit_message_template") String publishCommitMessageTemplate,
            @JsonProperty("publish_pr_title_template") String publishPrTitleTemplate,
            @JsonProperty("publish_pr_body_template") String publishPrBodyTemplate,
            @JsonProperty("human_approval_commit_message_template") String humanApprovalCommitMessageTemplate,
            @JsonProperty("takeover_snapshot_commit_message_template") String takeoverSnapshotCommitMessageTemplate,
            @JsonProperty("publish_commit_message_is_default") boolean publishCommitMessageIsDefault,
            @JsonProperty("publish_pr_title_is_default") boolean publishPrTitleIsDefault,
            @JsonProperty("publish_pr_body_is_default") boolean publishPrBodyIsDefault,
            @JsonProperty("human_approval_commit_message_is_default") boolean humanApprovalCommitMessageIsDefault,
            @JsonProperty("takeover_snapshot_commit_message_is_default") boolean takeoverSnapshotCommitMessageIsDefault
    ) {
        static ProjectPublicationTemplatesResponse from(ProjectPublicationTemplatesResult result) {
            return new ProjectPublicationTemplatesResponse(
                    result.projectId(),
                    result.publishCommitMessageTemplate(),
                    result.publishPrTitleTemplate(),
                    result.publishPrBodyTemplate(),
                    result.humanApprovalCommitMessageTemplate(),
                    result.takeoverSnapshotCommitMessageTemplate(),
                    result.publishCommitMessageIsDefault(),
                    result.publishPrTitleIsDefault(),
                    result.publishPrBodyIsDefault(),
                    result.humanApprovalCommitMessageIsDefault(),
                    result.takeoverSnapshotCommitMessageIsDefault()
            );
        }
    }


}
