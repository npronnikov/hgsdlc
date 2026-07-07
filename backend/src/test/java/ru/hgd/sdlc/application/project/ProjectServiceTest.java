package ru.hgd.sdlc.application.project;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRulesMaterializationPolicy;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.application.project.command.CreateProjectCommand;
import ru.hgd.sdlc.application.project.command.UpdateProjectCommand;
import ru.hgd.sdlc.application.project.command.UpdateProjectRulesCommand;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.result.ProjectResult;

class ProjectServiceTest {

    @Test
    void createUsesDefaultBranchWhenMissing() {
        ProjectRepository repository = Mockito.mock(ProjectRepository.class);
        Mockito.when(repository.saveAndFlush(Mockito.any(Project.class)))
                .thenAnswer((invocation) -> invocation.getArgument(0));

        ProjectService service = new ProjectService(repository);
        ProjectResult result = service.create(new CreateProjectCommand(
                "My Project",
                null,
                "https://example.com/repo.git",
                null,
                null
        ));

        Assertions.assertEquals("main", result.defaultBranch());
        Assertions.assertEquals(ProjectStatus.ACTIVE, result.status());
        Assertions.assertNotNull(result.id());
    }

    @Test
    void updateFailsWhenResourceVersionMismatched() {
        UUID projectId = UUID.randomUUID();
        ProjectRepository repository = Mockito.mock(ProjectRepository.class);
        Mockito.when(repository.findById(projectId)).thenReturn(Optional.of(existingProject(projectId, 3L)));

        ProjectService service = new ProjectService(repository);

        Assertions.assertThrows(
                ConflictException.class,
                () -> service.update(new UpdateProjectCommand(
                        projectId,
                        "New Name",
                        null,
                        null,
                        null,
                        null,
                        1L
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

        ProjectService service = new ProjectService(repository);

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
                3L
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
}
