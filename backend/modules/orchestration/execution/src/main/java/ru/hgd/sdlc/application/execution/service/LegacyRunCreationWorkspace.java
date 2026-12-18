package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.service.RunUserFilePreparation.PreparedUserFile;
import ru.hgd.sdlc.application.execution.service.RunUserFileService.StoredUserFile;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** Local workspace I/O for Run creation without an assigned worker. */
@Component
@RequiredArgsConstructor
public class LegacyRunCreationWorkspace {
    private static final Logger log = LoggerFactory.getLogger(LegacyRunCreationWorkspace.class);

    private final RunWorkspacePaths paths;
    private final WorkspaceFs workspaceFs;
    private final RunUserFileService userFileService;
    private final WorkspacePort workspacePort;

    Path resolveRoot(String workspaceRoot, UUID runId) {
        return paths.resolveRunWorkspaceRoot(workspaceRoot, runId);
    }

    List<StoredUserFile> materializeUserFiles(Path runWorkspaceRoot, List<PreparedUserFile> files) {
        var storedFiles = userFileService.materializeUserFiles(runWorkspaceRoot, files);
        workspaceFs.createDirectories(runWorkspaceRoot);
        return storedFiles;
    }

    // best-effort: очистка не должна маскировать исходную ошибку создания рана
    void deleteAfterFailedCreation(Path runWorkspaceRoot) {
        if (!workspaceFs.exists(runWorkspaceRoot)) {
            return;
        }
        try {
            for (Path descendant : workspacePort.listDescendantsReverse(runWorkspaceRoot)) {
                workspacePort.deleteIfExists(descendant);
            }
            workspacePort.deleteIfExists(runWorkspaceRoot);
        } catch (IOException | RuntimeException ex) {
            log.warn("run workspace cleanup after failed create failed: {}", runWorkspaceRoot, ex);
        }
    }
}
