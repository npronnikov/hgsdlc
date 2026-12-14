package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

class RunWorkspacePathsContainerTest {

    @TempDir
    Path tempDir;

    @Test
    void containerPathsSeparateRunRootRunScopeAndPrimaryRepo() {
        RunWorkspacePaths paths = paths();
        RunEntity run = runEntityWithWorkspaceRoot(tempDir.resolve("run-1").toString());
        Path runRoot = paths.resolveRunWorkspaceRoot(run);

        Assertions.assertEquals(runRoot.resolve(".hgsdlc"), paths.resolveRunScopeRoot(runRoot));
        Assertions.assertEquals(runRoot.resolve("main"), paths.resolvePrimaryRepositoryRoot(run));
        Assertions.assertEquals(runRoot, paths.resolveAgentWorkingDirectory(run));
    }

    @Test
    void projectRootAlwaysUsesMainRepositoryFolder() throws Exception {
        RunWorkspacePaths paths = paths();
        RunEntity runWithRootGit = runEntityWithWorkspaceRoot(tempDir.resolve("run-2").toString());
        Path runRoot = paths.resolveRunWorkspaceRoot(runWithRootGit);
        Files.createDirectories(runRoot.resolve(".git"));

        Assertions.assertEquals(runRoot.resolve("main"), paths.resolveProjectRoot(runWithRootGit));

        RunEntity newRun = runEntityWithWorkspaceRoot(tempDir.resolve("run-3").toString());
        Assertions.assertEquals(
                paths.resolveRunWorkspaceRoot(newRun).resolve("main"),
                paths.resolveProjectRoot(newRun));
    }

    @Test
    void missingStoredRootUsesConfiguredWorkspaceParent() {
        RunEntity run = runEntityWithWorkspaceRoot(" ");
        Assertions.assertEquals(tempDir.resolve("runs").resolve(run.getId().toString()), paths().resolveRunWorkspaceRoot(run));
    }

    private RunWorkspacePaths paths() {
        return new RunWorkspacePaths(tempDir::toString, new WorkspaceFs(new DefaultWorkspaceAdapter()));
    }

    private RunEntity runEntityWithWorkspaceRoot(String workspaceRoot) {
        return RunEntity.builder()
                .id(UUID.randomUUID())
                .workspaceRoot(workspaceRoot)
                .build();
    }
}
