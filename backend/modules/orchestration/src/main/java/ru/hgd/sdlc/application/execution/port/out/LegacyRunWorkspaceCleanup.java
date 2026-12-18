package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.file.Path;
import java.util.Collection;
import java.util.List;

public interface LegacyRunWorkspaceCleanup {
    List<Path> resolveWorkspaceDirectories(List<RunEntity> runs);

    void deleteDirectoriesBestEffort(Collection<Path> directories);
}
