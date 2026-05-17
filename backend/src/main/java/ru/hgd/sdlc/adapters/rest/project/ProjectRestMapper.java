package ru.hgd.sdlc.adapters.rest.project;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.project.command.ArchiveProjectCommand;
import ru.hgd.sdlc.application.project.command.CreateProjectCommand;
import ru.hgd.sdlc.application.project.command.DeleteProjectCommand;
import ru.hgd.sdlc.application.project.command.UpdateProjectCommand;
import ru.hgd.sdlc.application.project.query.GetProjectQuery;
import ru.hgd.sdlc.application.project.query.ListProjectsQuery;
import ru.hgd.sdlc.application.project.result.ProjectResult;
import ru.hgd.sdlc.application.project.result.ProjectSummaryResult;

import java.util.UUID;

@Component
public class ProjectRestMapper {
    public ListProjectsQuery toListProjectsQuery() {
        return new ListProjectsQuery();
    }

    public GetProjectQuery toGetProjectQuery(UUID projectId) {
        return new GetProjectQuery(projectId);
    }

    public CreateProjectCommand toCreateProjectCommand(ProjectCreateRequest request) {
        if (request == null) {
            return null;
        }
        return new CreateProjectCommand(request.name(), request.description(), request.repoUrl(), request.defaultBranch());
    }

    public UpdateProjectCommand toUpdateProjectCommand(UUID projectId, ProjectUpdateRequest request) {
        if (request == null) {
            return null;
        }
        return new UpdateProjectCommand(
                projectId,
                request.name(),
                request.description(),
                request.repoUrl(),
                request.defaultBranch(),
                request.resourceVersion()
        );
    }

    public ArchiveProjectCommand toArchiveProjectCommand(UUID projectId) {
        return new ArchiveProjectCommand(projectId);
    }

    public DeleteProjectCommand toDeleteProjectCommand(UUID projectId) {
        return new DeleteProjectCommand(projectId);
    }

    public ProjectResponse toProjectResponse(ProjectResult result) {
        return new ProjectResponse(
                result.id(),
                result.name(),
                result.description(),
                result.repoUrl(),
                result.defaultBranch(),
                result.status().name().toLowerCase(),
                result.lastRunId(),
                result.createdAt(),
                result.updatedAt(),
                result.resourceVersion()
        );
    }

    public ProjectSummaryResponse toProjectSummaryResponse(ProjectSummaryResult result) {
        return new ProjectSummaryResponse(
                result.id(),
                result.name(),
                result.description(),
                result.repoUrl(),
                result.defaultBranch(),
                result.status().name().toLowerCase(),
                result.lastRunId(),
                result.updatedAt(),
                result.resourceVersion()
        );
    }
}
