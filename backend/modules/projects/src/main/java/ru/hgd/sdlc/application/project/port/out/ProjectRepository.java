package ru.hgd.sdlc.application.project.port.out;

import ru.hgd.sdlc.application.project.port.in.ProjectRuntimeUpdates;
import ru.hgd.sdlc.application.project.port.in.ProjectSettingsCommands;
import ru.hgd.sdlc.application.project.port.in.ProjectTransactionQueries;
import ru.hgd.sdlc.domain.project.Project;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface ProjectRepository extends ProjectTransactionQueries, ProjectRuntimeUpdates, ProjectSettingsCommands {
    List<Project> findByLastRunIdIn(Collection<UUID> runIds);
    Project save(Project project);
    Project saveAndFlush(Project project);
    List<Project> saveAll(List<Project> projects);
}
