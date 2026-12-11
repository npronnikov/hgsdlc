package ru.hgd.sdlc.application.execution.service;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.LocalArtifactContentReader;
import ru.hgd.sdlc.application.execution.result.ArtifactContentResult;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;

public class RunArtifactContentService implements LocalArtifactContentReader {
    private final ExecutionRunRepository runRepository;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final WorkspacePort workspacePort;

    public RunArtifactContentService(ExecutionRunRepository runRepository,
            ExecutionArtifactVersionRepository artifactVersionRepository, WorkspacePort workspacePort) {
        this.runRepository = runRepository;
        this.artifactVersionRepository = artifactVersionRepository;
        this.workspacePort = workspacePort;
    }

    @Override
    @Transactional(readOnly = true)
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
        return new ArtifactContentResult(artifact, content);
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
