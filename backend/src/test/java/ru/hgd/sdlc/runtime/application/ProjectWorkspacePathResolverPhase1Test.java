package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolution;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolver;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

class ProjectWorkspacePathResolverPhase1Test {

    @TempDir
    Path tempDir;

    @Test
    void multirepoSnapshotPathResolvesUnderRunRootAliasFolder() {
        TestFixture fixture = fixture(List.of("main", "api"));

        ProjectWorkspacePathResolution result = fixture.resolver.resolveProjectPath(fixture.run, "api/src/App.java");

        Assertions.assertEquals("api", result.repoSlug());
        Assertions.assertEquals("src/App.java", result.repoRelativePath());
        Assertions.assertEquals("api/src/App.java", result.workspacePath());
        Assertions.assertEquals(fixture.runRoot.resolve("api/src/App.java"), result.absolutePath());
    }

    @Test
    void singleRepoPlainPathStillResolvesToMainCompatibility() {
        TestFixture fixture = fixture(List.of("main"));

        ProjectWorkspacePathResolution result = fixture.resolver.resolveProjectPath(fixture.run, "src/App.java");

        Assertions.assertEquals("main", result.repoSlug());
        Assertions.assertEquals("main/src/App.java", result.workspacePath());
        Assertions.assertEquals(fixture.runRoot.resolve("main/src/App.java"), result.absolutePath());
    }

    @Test
    void singleRepoExplicitSelectedAliasResolvesUnderSelectedAliasFolder() {
        TestFixture fixture = fixture(List.of("hgsdlc"));

        ProjectWorkspacePathResolution result = fixture.resolver.resolveProjectPath(fixture.run, "hgsdlc/src/App.java");

        Assertions.assertEquals("hgsdlc", result.repoSlug());
        Assertions.assertEquals("src/App.java", result.repoRelativePath());
        Assertions.assertEquals("hgsdlc/src/App.java", result.workspacePath());
        Assertions.assertEquals(fixture.runRoot.resolve("hgsdlc/src/App.java"), result.absolutePath());
        Assertions.assertTrue(result.explicitRepoPrefix());
    }

    private TestFixture fixture(List<String> aliases) {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        WorkspaceFs workspaceFs = new WorkspaceFs(new DefaultWorkspaceAdapter());
        RunWorkspacePaths paths = new RunWorkspacePaths(settingsService, workspaceFs);
        Path runRoot = tempDir.resolve("run");
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .workspaceRoot(runRoot.toString())
                .build();
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(aliases.stream()
                .map(alias -> new RunRepositoryWorkspace(
                        run.getId(),
                        alias,
                        runRoot.resolve(alias),
                        "https://example.com/" + alias + ".git",
                        "main",
                        "codex/test",
                        null
                ))
                .toList());
        return new TestFixture(
                runRoot,
                run,
                new ProjectWorkspacePathResolver(paths, runRepositoryWorkspaceService)
        );
    }

    private record TestFixture(
            Path runRoot,
            RunEntity run,
            ProjectWorkspacePathResolver resolver
    ) {
    }
}
