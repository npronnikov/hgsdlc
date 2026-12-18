package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.service.RunUserFilePreparation.PreparedUserFile;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** Preparation for historical launches that have no assigned worker. */
public interface LegacyRunPreparation {
    String resolveFlowYaml(FlowVersion version);

    boolean allowsParallelRuns();

    Path resolveWorkspaceRoot(UUID runId);

    List<StoredUserFile> materializeUserFiles(Path runWorkspaceRoot, List<PreparedUserFile> files);

    void deleteAfterFailedCreation(Path runWorkspaceRoot);

    record StoredUserFile(List<String> entries, String name, long sizeBytes, String sha256) {
    }
}
