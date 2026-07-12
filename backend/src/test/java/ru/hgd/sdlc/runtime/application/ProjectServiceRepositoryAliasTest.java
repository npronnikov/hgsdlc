package ru.hgd.sdlc.runtime.application;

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

        ProjectService service = new ProjectService(projectRepository, repositoryRefs);

        service.create(new CreateProjectCommand(
                "HGS DLC",
                null,
                "git@example.com:org/hgsdlc.git",
                "main",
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
    void createProjectWithoutRepositoryListStillKeepsLegacyMainFallback() {
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        ProjectRepositoryRefRepository repositoryRefs = Mockito.mock(ProjectRepositoryRefRepository.class);
        Mockito.when(projectRepository.saveAndFlush(Mockito.any(Project.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(repositoryRefs.saveAll(Mockito.anyList()))
                .thenAnswer(invocation -> invocation.getArgument(0));

        ProjectService service = new ProjectService(projectRepository, repositoryRefs);

        service.create(new CreateProjectCommand(
                "Legacy",
                null,
                "git@example.com:org/legacy.git",
                "main",
                null,
                List.of()
        ));

        ArgumentCaptor<List<ProjectRepositoryEntity>> captor = ArgumentCaptor.forClass(List.class);
        Mockito.verify(repositoryRefs).saveAll(captor.capture());
        Assertions.assertEquals("main", captor.getValue().getFirst().getAlias());
    }
}
