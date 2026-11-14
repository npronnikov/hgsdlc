package ru.hgd.sdlc.runtime.support;

import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;

import java.time.Instant;
import java.util.UUID;

/** Direct RunState fixtures still need a real project for transactional creation admission. */
public final class RunTestProjects {
    private RunTestProjects() {}

    public static UUID activeProject(ProjectRepository projects) {
        var now = Instant.now();
        return projects.save(Project.builder().id(UUID.randomUUID()).name("Run transaction fixture")
                .teamId(Project.DEFAULT_TEAM_ID).status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now)
                .build()).getId();
    }
}
