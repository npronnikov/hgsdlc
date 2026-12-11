package ru.hgd.sdlc.application.project.port.in;

import ru.hgd.sdlc.application.project.query.GetProjectAutonomyQuery;
import ru.hgd.sdlc.application.project.result.ProjectAutonomyResult;

public interface ProjectAutonomyQueryUseCase {
    ProjectAutonomyResult getAutonomy(GetProjectAutonomyQuery query);
}
