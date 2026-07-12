package ru.hgd.sdlc.application.project;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRulesMaterializationPolicy;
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
    void createUsesDefaultBranchWhenMissing() {
        ProjectRepository repository = Mockito.mock(ProjectRepository.class);
        Mockito.when(repository.saveAndFlush(Mockito.any(Project.class)))
                .thenAnswer((invocation) -> invocation.getArgument(0));

        ProjectRepositoryRefRepository repositoryRefs = repositoryRefsReturningSaved();
        ProjectService service = new ProjectService(repository, repositoryRefs);
        ProjectResult result = service.create(new CreateProjectCommand(
                "My Project",
                null,
                "https://example.com/repo.git",
                null,
                null,
                List.of()
        ));

        Assertions.assertEquals("main", result.defaultBranch());
        Assertions.assertEquals(ProjectStatus.ACTIVE, result.status());
        Assertions.assertNotNull(result.id());
    }

    @Test
    void createProjectCreatesMainRepositoryWhenRepositoriesAreOmitted() {
        ProjectRepository repository = Mockito.mock(ProjectRepository.class);
        Mockito.when(repository.saveAndFlush(Mockito.any(Project.class)))
                .thenAnswer((invocation) -> invocation.getArgument(0));
        ProjectRepositoryRefRepository repositoryRefs = repositoryRefsReturningSaved();

        ProjectService service = new ProjectService(repository, repositoryRefs);
        ProjectResult result = service.create(new CreateProjectCommand(
                "Roadmap",
                null,
                "https://example.com/roadmap.git",
                "main",
                Project.DEFAULT_TEAM_ID,
                List.of()
        ));

        Assertions.assertEquals(List.of("main"), result.repositories().stream().map(ProjectRepositoryResult::alias).toList());
        Assertions.assertEquals("https://example.com/roadmap.git", result.repositories().getFirst().repoUrl());
    }

    @Test
    void updateProjectMirrorsFirstRepositoryWithoutMainAlias() {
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
                existing.getRepoUrl(),
                existing.getDefaultBranch(),
                existing.getTeamId(),
                existing.getResourceVersion(),
                List.of(new ProjectRepositoryCommand("frontend", "https://example.com/frontend.git", "main"))
        ));

        Assertions.assertEquals("https://example.com/frontend.git", result.repoUrl());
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
                existing.getRepoUrl(),
                existing.getDefaultBranch(),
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
                        null,
                        null,
                        1L,
                        null
                ))
        );
    }

    @Test
    void updateRulesChangesRulesFieldsWithoutTouchingGenericProjectUpdate() {
        UUID projectId = UUID.randomUUID();
        Project existing = existingProject(projectId, 3L);
        ProjectRepository repository = Mockito.mock(ProjectRepository.class);
        Mockito.when(repository.findById(projectId)).thenReturn(Optional.of(existing));
        Mockito.when(repository.saveAndFlush(Mockito.any(Project.class))).thenAnswer((invocation) -> invocation.getArgument(0));

        ProjectService service = new ProjectService(repository, repositoryRefsReturningSaved());

        ProjectResult rulesUpdated = service.updateRules(new UpdateProjectRulesCommand(
                projectId,
                "# Team rules\n",
                "PROJECT_DEFINED",
                3L
        ));

        Assertions.assertEquals("# Team rules\n", rulesUpdated.rulesMarkdown());
        Assertions.assertEquals(ProjectRulesMaterializationPolicy.PROJECT_DEFINED, rulesUpdated.rulesMaterializationPolicy());

        ProjectResult genericUpdated = service.update(new UpdateProjectCommand(
                projectId,
                "New Name",
                null,
                null,
                null,
                null,
                3L,
                null
        ));

        Assertions.assertEquals("# Team rules\n", genericUpdated.rulesMarkdown());
        Assertions.assertEquals(ProjectRulesMaterializationPolicy.PROJECT_DEFINED, genericUpdated.rulesMaterializationPolicy());
    }

    private Project existingProject(UUID id, long resourceVersion) {
        Instant now = Instant.now();
        Project project = new Project();
        project.setId(id);
        project.setName("Existing");
        project.setDescription("Existing description");
        project.setRepoUrl("https://example.com/old.git");
        project.setDefaultBranch("main");
        project.setRulesMarkdown("existing rules");
        project.setRulesMaterializationPolicy(ProjectRulesMaterializationPolicy.REPO_DEFINED);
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
