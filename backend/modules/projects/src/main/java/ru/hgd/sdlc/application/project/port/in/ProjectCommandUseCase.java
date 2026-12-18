package ru.hgd.sdlc.application.project.port.in;

import ru.hgd.sdlc.application.project.command.ArchiveProjectCommand;
import ru.hgd.sdlc.application.project.command.CreateProjectCommand;
import ru.hgd.sdlc.application.project.command.DeleteProjectCommand;
import ru.hgd.sdlc.application.project.command.RestoreProjectCommand;
import ru.hgd.sdlc.application.project.command.UpdateProjectCommand;
import ru.hgd.sdlc.application.project.command.UpdateProjectRulesCommand;
import ru.hgd.sdlc.application.project.result.ProjectResult;

public interface ProjectCommandUseCase {
    ProjectResult create(CreateProjectCommand command);

    ProjectResult update(UpdateProjectCommand command);

    ProjectResult updateRules(UpdateProjectRulesCommand command);

    ProjectResult archive(ArchiveProjectCommand command);

    ProjectResult restore(RestoreProjectCommand command);

    void delete(DeleteProjectCommand command);
}
