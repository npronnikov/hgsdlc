package ru.hgd.sdlc.application.project;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.application.project.command.CreateProjectCommand;
import ru.hgd.sdlc.application.project.command.ProjectRepositoryCommand;
import ru.hgd.sdlc.application.project.command.UpdateProjectCommand;
import ru.hgd.sdlc.application.project.command.UpdateProjectRulesCommand;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.project.result.ProjectResult;
import ru.hgd.sdlc.application.project.result.ProjectRepositoryResult;

class ProjectServiceTest {

    @Test
    void createRequiresRepositories() {
        ProjectRepository repository = Mockito.mock(ProjectRepository.class);
        Mockito.when(repository.saveAndFlush(Mockito.any(Project.class)))
                .thenAnswer((invocation) -> invocation.getArgument(0));

        ProjectRepositoryRefRepository repositoryRefs = repositoryRefsReturningSaved();
        ProjectService service = new ProjectService(repository, repositoryRefs);

        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.create(new CreateProjectCommand(
                "My Project",
                null,
                null,
                List.of()
        )));

        Assertions.assertEquals("project repositories must include at least one repository", ex.getMessage());
    }

    @Test
    void createUsesRepositoryDefaultBranchWhenMissing() {
        ProjectRepository repository = Mockito.mock(ProjectRepository.class);
        Mockito.when(repository.saveAndFlush(Mockito.any(Project.class)))
                .thenAnswer((invocation) -> invocation.getArgument(0));
        ProjectRepositoryRefRepository repositoryRefs = repositoryRefsReturningSaved();

        ProjectService service = new ProjectService(repository, repositoryRefs);
        ProjectResult result = service.create(new CreateProjectCommand(
                "Roadmap",
                null,
                Project.DEFAULT_TEAM_ID,
                List.of(new ProjectRepositoryCommand("main", "https://example.com/roadmap.git", null))
        ));

        Assertions.assertEquals(List.of("main"), result.repositories().stream().map(ProjectRepositoryResult::alias).toList());
        Assertions.assertEquals("https://example.com/roadmap.git", result.repositories().getFirst().repoUrl());
        Assertions.assertEquals("main", result.repositories().getFirst().defaultBranch());
        Assertions.assertEquals(ProjectStatus.ACTIVE, result.status());
        Assertions.assertNotNull(result.id());
    }

    @Test
    void updateProjectWithRepositoriesDoesNotMirrorFirstRepositoryToProject() {
        UUID projectId = UUID.randomUUID();
        Project existing = existingProject(projectId, 3L);
        ProjectRepository repository = Mockito.mock(ProjectRepository.class);
        Mockito.when(repository.findById(projectId)).thenReturn(Optional.of(existing));
        Mockito.when(repository.saveAndFlush(Mockito.any(Project.class)))
                .thenAnswer((invocation) -> invocation.getArgument(0));
        ProjectService service = new ProjectService(repository, repositoryRefsReturningSaved());

        ProjectResult result = service.update(new UpdateProjectCommand(
                projectId,
                existing.getName(),
                existing.getDescription(),
                existing.getTeamId(),
                existing.getResourceVersion(),
                List.of(new ProjectRepositoryCommand("frontend", "https://example.com/frontend.git", "main"))
        ));

        Assertions.assertEquals(List.of("frontend"), result.repositories().stream().map(ProjectRepositoryResult::alias).toList());
    }

    @Test
    void updateProjectRejectsDuplicateRepositoryAliases() {
        UUID projectId = UUID.randomUUID();
        Project existing = existingProject(projectId, 3L);
        ProjectRepository repository = Mockito.mock(ProjectRepository.class);
        Mockito.when(repository.findById(projectId)).thenReturn(Optional.of(existing));
        ProjectService service = new ProjectService(repository, repositoryRefsReturningSaved());

        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.update(new UpdateProjectCommand(
                projectId,
                existing.getName(),
                existing.getDescription(),
                existing.getTeamId(),
                existing.getResourceVersion(),
                List.of(
                        new ProjectRepositoryCommand("main", "https://example.com/a.git", "main"),
                        new ProjectRepositoryCommand("main", "https://example.com/b.git", "main")
                )
        )));

        Assertions.assertEquals("duplicate repository alias: main", ex.getMessage());
    }

    @Test
    void updateFailsWhenResourceVersionMismatched() {
        UUID projectId = UUID.randomUUID();
        ProjectRepository repository = Mockito.mock(ProjectRepository.class);
        Mockito.when(repository.findById(projectId)).thenReturn(Optional.of(existingProject(projectId, 3L)));

        ProjectService service = new ProjectService(repository, repositoryRefsReturningSaved());

        Assertions.assertThrows(
                ConflictException.class,
                () -> service.update(new UpdateProjectCommand(
                        projectId,
                        "New Name",
                        null,
                        null,
                        1L,
                        null
                ))
        );
    }

    @Test
    void updateRulesChangesBootstrapTemplateWithoutTouchingGenericProjectUpdate() {
        UUID projectId = UUID.randomUUID();
        Project existing = existingProject(projectId, 3L);
        ProjectRepository repository = Mockito.mock(ProjectRepository.class);
        Mockito.when(repository.findById(projectId)).thenReturn(Optional.of(existing));
        Mockito.when(repository.saveAndFlush(Mockito.any(Project.class))).thenAnswer((invocation) -> invocation.getArgument(0));

        ProjectService service = new ProjectService(repository, repositoryRefsReturningSaved());

        ProjectResult rulesUpdated = service.updateRules(new UpdateProjectRulesCommand(
                projectId,
                "# Team rules\n",
                3L
        ));

        Assertions.assertEquals("# Team rules\n", rulesUpdated.rulesBootstrapMarkdown());

        ProjectResult genericUpdated = service.update(new UpdateProjectCommand(
                projectId,
                "New Name",
                null,
                null,
                3L,
                null
        ));

        Assertions.assertEquals("# Team rules\n", genericUpdated.rulesBootstrapMarkdown());
    }

    private Project existingProject(UUID id, long resourceVersion) {
        Instant now = Instant.now();
        Project project = new Project();
        project.setId(id);
        project.setName("Existing");
        project.setDescription("Existing description");
        project.setRulesBootstrapMarkdown("existing rules");
        project.setStatus(ProjectStatus.ACTIVE);
        project.setCreatedAt(now);
        project.setUpdatedAt(now);
        project.setResourceVersion(resourceVersion);
        return project;
    }

    private ProjectRepositoryRefRepository repositoryRefsReturningSaved() {
        ProjectRepositoryRefRepository repository = Mockito.mock(ProjectRepositoryRefRepository.class);
        Mockito.when(repository.saveAll(Mockito.anyList())).thenAnswer((invocation) -> invocation.getArgument(0));
        Mockito.when(repository.findByProjectIdOrderByAliasAsc(Mockito.any(UUID.class))).thenReturn(List.of());
        return repository;
    }
}
