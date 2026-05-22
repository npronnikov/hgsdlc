package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolution;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolver;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.file.Path;
import java.util.UUID;

class ProjectWorkspacePathResolverPhase0Test {

    @TempDir
    Path tempDir;

    @Test
    void plainPathWithoutMainPrefixResolvesToPrimaryRepo() {
        TestFixture fixture = fixture();

        ProjectWorkspacePathResolution result = fixture.resolver.resolveProjectPath(fixture.run, "src/App.java");

        Assertions.assertEquals("main", result.repoSlug());
        Assertions.assertEquals("src/App.java", result.repoRelativePath());
        Assertions.assertEquals("main/src/App.java", result.workspacePath());
        Assertions.assertFalse(result.explicitRepoPrefix());
        Assertions.assertEquals(fixture.paths.resolveProjectRoot(fixture.run).resolve("src/App.java"), result.absolutePath());
    }

    @Test
    void plainPathWithMainPrefixResolvesToSamePrimaryRepoFile() {
        TestFixture fixture = fixture();

        ProjectWorkspacePathResolution result = fixture.resolver.resolveProjectPath(fixture.run, "main/src/App.java");

        Assertions.assertEquals("main", result.repoSlug());
        Assertions.assertEquals("src/App.java", result.repoRelativePath());
        Assertions.assertEquals("main/src/App.java", result.workspacePath());
        Assertions.assertTrue(result.explicitRepoPrefix());
    }

    @Test
    void plainPathWithDotSlashMainPrefixResolvesToPrimaryRepoFile() {
        TestFixture fixture = fixture();

        ProjectWorkspacePathResolution result = fixture.resolver.resolveProjectPath(fixture.run, "./main/src/App.java");

        Assertions.assertEquals("src/App.java", result.repoRelativePath());
        Assertions.assertEquals("main/src/App.java", result.workspacePath());
        Assertions.assertTrue(result.explicitRepoPrefix());
    }

    @Test
    void pathEscapeIsRejectedAfterPrefixRemoval() {
        TestFixture fixture = fixture();

        RunStepService.NodeFailureException ex = Assertions.assertThrows(
                RunStepService.NodeFailureException.class,
                () -> fixture.resolver.resolveProjectPath(fixture.run, "main/../secret.txt"));

        Assertions.assertEquals("PATH_POLICY_VIOLATION", ex.getErrorCode());
    }

    @Test
    void globWithoutMainPrefixIsAllowedInPhase0AndTargetsPrimaryRepo() {
        TestFixture fixture = fixture();

        ProjectWorkspacePathResolution result = fixture.resolver.resolveProjectGlob(fixture.run, "src/**/*.java");

        Assertions.assertEquals("main", result.repoSlug());
        Assertions.assertEquals("src/**/*.java", result.repoRelativePath());
        Assertions.assertTrue(result.glob());
    }

    @Test
    void globWithWildcardIsNormalizedWithoutHostPathParsing() {
        TestFixture fixture = fixture();

        ProjectWorkspacePathResolution result = fixture.resolver.resolveProjectGlob(
                fixture.run, "./openspec/changes/*/../*/proposal.md");

        Assertions.assertEquals("openspec/changes/*/proposal.md", result.repoRelativePath());
        Assertions.assertEquals("main/openspec/changes/*/proposal.md", result.workspacePath());
        Assertions.assertTrue(result.glob());
    }

    private TestFixture fixture() {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        WorkspaceFs workspaceFs = new WorkspaceFs(new DefaultWorkspaceAdapter());
        RunWorkspacePaths paths = new RunWorkspacePaths(settingsService, workspaceFs);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .workspaceRoot(tempDir.resolve("run").toString())
                .build();
        return new TestFixture(paths, new ProjectWorkspacePathResolver(paths), run);
    }

    private record TestFixture(
            RunWorkspacePaths paths,
            ProjectWorkspacePathResolver resolver,
            RunEntity run
    ) {
    }
}
