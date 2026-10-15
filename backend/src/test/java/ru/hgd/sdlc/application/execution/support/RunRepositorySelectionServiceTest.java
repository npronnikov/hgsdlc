package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.settings.AgentTemplateLoaderTestSupport;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;

import java.util.List;
import java.util.UUID;

class RunRepositorySelectionServiceTest {
    @Test
    void selectedRepositoriesPreserveRequestedAliasOrder() {
        UUID projectId = UUID.randomUUID();
        ProjectRepositoryRefRepository repositoryRefs = Mockito.mock(ProjectRepositoryRefRepository.class);
        Mockito.when(repositoryRefs.findByProjectIdOrderByAliasAsc(projectId)).thenReturn(List.of(
                repository(projectId, "api"),
                repository(projectId, "web")
        ));

        RunRepositorySelectionService service = new RunRepositorySelectionService(repositoryRefs, AgentTemplateLoaderTestSupport.fromApplicationConfig());

        List<ProjectRepositoryEntity> selected = service.resolveSelectedRepositories(projectId, List.of("web", "api"));

        Assertions.assertEquals(List.of("web", "api"), selected.stream().map(ProjectRepositoryEntity::getAlias).toList());
    }

    private ProjectRepositoryEntity repository(UUID projectId, String alias) {
        return ProjectRepositoryEntity.builder()
                .id(UUID.randomUUID())
                .projectId(projectId)
                .alias(alias)
                .repoUrl("https://example.com/" + alias + ".git")
                .defaultBranch("main")
                .build();
    }
}
