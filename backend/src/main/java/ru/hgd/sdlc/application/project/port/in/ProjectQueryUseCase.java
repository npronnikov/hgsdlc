package ru.hgd.sdlc.application.project.port.in;

import ru.hgd.sdlc.application.project.query.GetProjectQuery;
import ru.hgd.sdlc.application.project.query.ListProjectsQuery;
import ru.hgd.sdlc.application.project.result.ProjectResult;
import ru.hgd.sdlc.application.project.result.ProjectSummaryResult;

import java.util.List;

public interface ProjectQueryUseCase {
    List<ProjectSummaryResult> list(ListProjectsQuery query);

    ProjectResult get(GetProjectQuery query);
}
