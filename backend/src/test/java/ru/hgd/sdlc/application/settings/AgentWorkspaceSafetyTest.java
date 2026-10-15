package ru.hgd.sdlc.application.settings;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import ru.hgd.sdlc.application.execution.support.RunRepositorySelectionService;
import ru.hgd.sdlc.application.project.ProjectScmProviderValidator;
import ru.hgd.sdlc.application.project.ProjectService;
import ru.hgd.sdlc.application.project.command.CreateProjectCommand;
import ru.hgd.sdlc.application.project.command.ProjectRepositoryCommand;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.UUID;

class AgentWorkspaceSafetyTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path workspace;
    private ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
                .withUserConfiguration(CodingAgentCatalogProperties.class, AgentTemplateLoader.class,
                        CodingAgentCatalogService.class)
                .withPropertyValues("runtime.agent-descriptors.custom.default=true",
                        "runtime.agent-descriptors.custom.label=Custom",
                        "runtime.agent-descriptors.custom.launch-command=custom --acp",
                        "runtime.agent-descriptors.custom.skills-path=shared/skills");
    }

    @Test
    void catalogReservesConfiguredTopLevelWorkspacePaths() {
        context().run(context -> assertTrue(context.getBean(CodingAgentCatalogService.class)
                .catalog().reservedRepositoryAliases().contains("shared")));
    }

    @Test
    void projectCreationRejectsAliasOverlappingAgentWorkspace() {
        context().withUserConfiguration(ProjectService.class)
                .withBean(ProjectRepository.class, () -> mock(ProjectRepository.class))
                .withBean(ProjectRepositoryRefRepository.class, () -> mock(ProjectRepositoryRefRepository.class))
                .withBean(ProjectScmProviderValidator.class, () -> mock(ProjectScmProviderValidator.class))
                .run(context -> assertThrows(ValidationException.class,
                        () -> context.getBean(ProjectService.class).create(new CreateProjectCommand(
                                "Collision", null, Project.DEFAULT_TEAM_ID,
                                List.of(new ProjectRepositoryCommand("shared", "https://example.com/shared.git", "main"))))));
    }

    @Test
    void changedYamlRejectsCollidingAliasFromExistingProject() {
        UUID project = UUID.randomUUID();
        var refs = mock(ProjectRepositoryRefRepository.class);
        when(refs.findByProjectIdOrderByAliasAsc(project)).thenReturn(List.of(
                ProjectRepositoryEntity.builder().alias("shared").projectId(project).build()));
        context().withUserConfiguration(RunRepositorySelectionService.class)
                .withBean(ProjectRepositoryRefRepository.class, () -> refs)
                .run(context -> assertThrows(ValidationException.class,
                        () -> context.getBean(RunRepositorySelectionService.class)
                                .resolveSelectedRepositories(project, List.of("shared"))));
    }

    @Test
    void changedYamlRejectsExistingRunBeforeTouchingCheckout() throws Exception {
        var agents = AgentTemplateLoaderTestSupport.fromApplicationConfig(java.util.Map.of(
                "runtime.agent-descriptors.qwen.skills-path", "shared/skills"));
        var settings = mock(SettingsService.class);
        when(settings.requireRepositoryAlias(anyString())).thenAnswer(call -> agents.requireRepositoryAlias(call.getArgument(0)));
        var paths = mock(ru.hgd.sdlc.application.execution.support.RunWorkspacePaths.class);
        var repositories = mock(ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService.class);
        var run = ru.hgd.sdlc.domain.execution.RunEntity.builder().id(UUID.randomUUID()).build();
        when(paths.resolveRunWorkspaceRoot(run)).thenReturn(workspace);
        when(paths.resolveRunScopeRoot(workspace)).thenReturn(workspace.resolve(".hgsdlc"));
        java.nio.file.Path marker = workspace.resolve("shared/.git/keep");
        java.nio.file.Files.createDirectories(marker.getParent());
        java.nio.file.Files.writeString(marker, "existing checkout");
        when(repositories.repositoriesForRun(run)).thenReturn(List.of(
                new ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace(run.getId(), "shared",
                        workspace.resolve("shared"), "https://example.com/shared.git", "main", "work", null)));
        var port = new ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var bootstrap = new ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap(
                mock(ru.hgd.sdlc.application.execution.support.WorkBranchService.class), settings,
                new ru.hgd.sdlc.application.execution.support.WorkspaceFs(port), port,
                mock(ProjectRepository.class), mock(ru.hgd.sdlc.application.execution.RunStateTxService.class),
                mock(ru.hgd.sdlc.application.execution.AuditTxService.class),
                new ru.hgd.sdlc.application.execution.support.JsonPayloads(mapper), mapper, paths, repositories,
                mock(ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository.class),
                new ru.hgd.sdlc.application.execution.support.RepositoryRulesBootstrapSection());

        assertThrows(ValidationException.class, () -> bootstrap.ensureWorkspacePrepared(run));
        assertEquals("existing checkout", java.nio.file.Files.readString(marker));
    }
}
