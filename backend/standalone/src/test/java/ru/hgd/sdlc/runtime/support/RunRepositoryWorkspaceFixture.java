package ru.hgd.sdlc.runtime.support;

import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.file.Path;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public final class RunRepositoryWorkspaceFixture {
    private RunRepositoryWorkspaceFixture() {
    }

    public static RunRepositoryWorkspaceService singleRepository(RunWorkspacePaths paths) {
        var service = mock(RunRepositoryWorkspaceService.class);
        when(service.repositoriesForRun(any(RunEntity.class))).thenAnswer(invocation -> {
            RunEntity run = invocation.getArgument(0);
            Path root = paths.resolveProjectRoot(run);
            if (root == null) {
                root = paths.resolveRunWorkspaceRoot(run);
            }
            return List.of(new RunRepositoryWorkspace(run.getId(), "main", root, null,
                    run.getTargetBranch(), run.getWorkBranch(), null));
        });
        return service;
    }
}
