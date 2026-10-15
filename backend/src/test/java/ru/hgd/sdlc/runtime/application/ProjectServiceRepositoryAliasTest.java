package ru.hgd.sdlc.runtime.application;

import ru.hgd.sdlc.application.settings.AgentTemplateLoaderTestSupport;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.project.ProjectService;
import ru.hgd.sdlc.application.project.command.CreateProjectCommand;
import ru.hgd.sdlc.application.project.command.ProjectRepositoryCommand;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;

class ProjectServiceRepositoryAliasTest {
    @Test
    void createProjectUsesProvidedSingleRepositoryAliasWithoutMain() {
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        ProjectRepositoryRefRepository repositoryRefs = Mockito.mock(ProjectRepositoryRefRepository.class);
        Mockito.when(projectRepository.saveAndFlush(Mockito.any(Project.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(repositoryRefs.saveAll(Mockito.anyList()))
                .thenAnswer(invocation -> invocation.getArgument(0));

        ProjectService service = new ProjectService(projectRepository, repositoryRefs, AgentTemplateLoaderTestSupport.fromApplicationConfig());

        service.create(new CreateProjectCommand(
                "HGS DLC",
                null,
                null,
                List.of(new ProjectRepositoryCommand("hgsdlc", "git@example.com:org/hgsdlc.git", "develop"))
        ));

        ArgumentCaptor<List<ProjectRepositoryEntity>> captor = ArgumentCaptor.forClass(List.class);
        Mockito.verify(repositoryRefs).saveAll(captor.capture());
        List<ProjectRepositoryEntity> saved = captor.getValue();

        Assertions.assertEquals(1, saved.size());
        Assertions.assertEquals("hgsdlc", saved.getFirst().getAlias());
        Assertions.assertEquals("git@example.com:org/hgsdlc.git", saved.getFirst().getRepoUrl());
        Assertions.assertEquals("develop", saved.getFirst().getDefaultBranch());
    }

    @Test
    void createProjectWithoutRepositoryListIsRejected() {
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        ProjectRepositoryRefRepository repositoryRefs = Mockito.mock(ProjectRepositoryRefRepository.class);
        Mockito.when(projectRepository.saveAndFlush(Mockito.any(Project.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(repositoryRefs.saveAll(Mockito.anyList()))
                .thenAnswer(invocation -> invocation.getArgument(0));

        ProjectService service = new ProjectService(projectRepository, repositoryRefs, AgentTemplateLoaderTestSupport.fromApplicationConfig());

        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.create(new CreateProjectCommand(
                "Legacy",
                null,
                null,
                List.of()
        )));

        Assertions.assertEquals("project repositories must include at least one repository", ex.getMessage());
        Mockito.verify(repositoryRefs, Mockito.never()).saveAll(Mockito.anyList());
    }
}
