package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.LocalArtifactContentReader;
import ru.hgd.sdlc.application.execution.result.ArtifactContentResult;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import ru.hgd.sdlc.application.execution.result.ArtifactDownload;
import ru.hgd.sdlc.application.execution.port.out.LocalArtifactDownloadReader;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;

public class RunArtifactContentService implements LocalArtifactContentReader, LocalArtifactDownloadReader {
    private final ExecutionRunRepository runRepository;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final WorkspacePort workspacePort;
    private final GateArtifactSelection selection;
    private final RunWorkspacePaths paths;

    public RunArtifactContentService(ExecutionRunRepository runRepository,
            ExecutionArtifactVersionRepository artifactVersionRepository, WorkspacePort workspacePort,
            GateArtifactSelection selection, RunWorkspacePaths paths) {
        this.selection = selection;
        this.paths = paths;
        this.runRepository = runRepository;
        this.artifactVersionRepository = artifactVersionRepository;
        this.workspacePort = workspacePort;
    }

    @Override
    public ArtifactDownload openDownload(UUID runId, UUID gateId, UUID artifactVersionId, long expectedGateVersion) {
        var before = selection.require(runId, gateId, artifactVersionId, expectedGateVersion);
        try {
            var trustedRoot = paths.trustedDownloadRoot(runId, before.workspaceRoot());
            var runRoot = paths.resolveRunRoot(before.workspaceRoot(), runId);
            var file = Path.of(before.path());
            var permitted = before.scope() == ArtifactScope.PROJECT
                    ? paths.resolveProjectScopeRoot(runRoot)
                    : paths.resolveRunScopeRoot(runRoot).resolve("nodes").resolve(before.producerNodeId())
                            .resolve("attempt-" + before.producerAttempt());
            if (!file.startsWith(permitted) || file.equals(permitted) || !permitted.normalize().startsWith(runRoot)) {
                throw new ArtifactDownload.Failure(ArtifactDownload.Reason.CONTENT_UNAVAILABLE);
            }
            var copy = workspacePort.openVerifiedSnapshot(trustedRoot, file, before.size(), before.checksum());
            try {
                var after = selection.require(runId, gateId, artifactVersionId, expectedGateVersion);
                if (!before.equals(after)) {
                    throw new ArtifactDownload.Failure(ArtifactDownload.Reason.ARTIFACT_VERSION_MISMATCH);
                }
                return new ArtifactDownload(before.filename(), before.size(), copy);
            } catch (RuntimeException | Error aborted) {
                try {
                    copy.close();
                } catch (IOException closing) {
                    aborted.addSuppressed(closing);
                }
                throw aborted;
            }
        } catch (WorkspacePort.FileVersionMismatchException mismatch) {
            throw new ArtifactDownload.Failure(ArtifactDownload.Reason.ARTIFACT_VERSION_MISMATCH);
        } catch (IOException | java.nio.file.InvalidPathException | SecurityException unavailable) {
            throw new ArtifactDownload.Failure(ArtifactDownload.Reason.CONTENT_UNAVAILABLE);
        }
    }

    @Override
    public ArtifactContentResult readArtifact(UUID runId, UUID artifactVersionId) {
        if (runRepository.findById(runId).isEmpty()) {
            throw new NotFoundException("Run not found: " + runId);
        }
        ArtifactVersionEntity artifact = artifactVersionRepository.findById(artifactVersionId)
                .orElseThrow(() -> new NotFoundException("Artifact version not found: " + artifactVersionId));
        if (!artifact.getRunId().equals(runId)) {
            throw new NotFoundException("Artifact version not found in run: " + artifactVersionId);
        }
        String content = readFileContent(Path.of(artifact.getPath()));
        if (content == null) {
            throw new NotFoundException("Artifact content not available: " + artifactVersionId);
        }
        return new ArtifactContentResult(RuntimeViewMapper.artifact(artifact), content);
    }

    private String readFileContent(Path path) {
        if (path == null || !workspacePort.exists(path) || workspacePort.isDirectory(path)) {
            return null;
        }
        try {
            long size = workspacePort.size(path);
            if (size > 512_000) {
                return null;
            }
            return workspacePort.readString(path, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            return null;
        }
    }
}
