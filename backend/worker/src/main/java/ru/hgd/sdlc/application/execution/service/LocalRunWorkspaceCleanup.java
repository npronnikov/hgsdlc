package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunWorkspaceCleanup;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class LocalRunWorkspaceCleanup implements LegacyRunWorkspaceCleanup {
    private static final Logger log = LoggerFactory.getLogger(LocalRunWorkspaceCleanup.class);
    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspacePort workspacePort;

    @Override
    public List<Path> resolveWorkspaceDirectories(List<RunEntity> runs) {
        Map<Path, Boolean> unique = new LinkedHashMap<>();
        for (RunEntity run : runs) {
            Path path = runWorkspacePaths.resolveRunWorkspaceRoot(run);
            if (path != null && workspacePort.exists(path) && workspacePort.isDirectory(path)) {
                unique.put(path, Boolean.TRUE);
            }
        }
        return List.copyOf(unique.keySet());
    }

    /**
     * Best-effort AFTER the rows are committed: a directory that fails to delete leaves an
     * orphaned folder with no DB rows — harmless for data integrity, but NOT retried later
     * (purge candidates are derived from run rows that no longer exist), so it leaks disk
     * until removed manually. Throwing here used to fail the whole request after
     * irreversible FS damage — the reverse order was the critical defect, this leak is the
     * accepted trade-off.
     */
    @Override
    public void deleteDirectoriesBestEffort(Collection<Path> directories) {
        for (Path directory : directories) {
            try {
                if (!workspacePort.exists(directory)) {
                    continue;
                }
                if (!workspacePort.isDirectory(directory)) {
                    workspacePort.deleteIfExists(directory);
                    continue;
                }
                for (Path descendant : workspacePort.listDescendantsReverse(directory)) {
                    workspacePort.deleteIfExists(descendant);
                }
                workspacePort.deleteIfExists(directory);
            } catch (IOException | RuntimeException ex) {
                log.warn("run purge: workspace directory left behind path={} reason={}", directory, ex.getMessage());
            }
        }
    }
}
