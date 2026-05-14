package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.RuntimeStepTxService;
import ru.hgd.sdlc.application.execution.command.SubmittedArtifact;
import ru.hgd.sdlc.application.execution.result.HumanInputEditableArtifact;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

@Component
public class GateSubmissionValidator {

    private final WorkspacePort workspacePort;
    private final WorkspaceFs workspaceFs;
    private final ArtifactPathResolver artifactPathResolver;
    private final RuntimeStepTxService runtimeStepTxService;

    public GateSubmissionValidator(
            WorkspacePort workspacePort,
            WorkspaceFs workspaceFs,
            ArtifactPathResolver artifactPathResolver,
            RuntimeStepTxService runtimeStepTxService
    ) {
        this.workspacePort = workspacePort;
        this.workspaceFs = workspaceFs;
        this.artifactPathResolver = artifactPathResolver;
        this.runtimeStepTxService = runtimeStepTxService;
    }

    public List<String> validateHumanInputOutputs(
            RunEntity run,
            NodeExecutionEntity execution,
            List<HumanInputEditableArtifact> allowedArtifacts,
            Map<String, String> checksumBeforeEdit
    ) {
        List<String> errors = new ArrayList<>();
        for (HumanInputEditableArtifact artifact : allowedArtifacts) {
            if (!artifact.required()) {
                continue;
            }
            Path path = artifactPathResolver.resolveProducedArtifactPath(run, execution, artifact.scope(), artifact.path());
            if (!workspacePort.exists(path) || workspacePort.isDirectory(path)) {
                errors.add("Required human_input artifact missing: " + artifact.path());
                continue;
            }
            if (isFileEmptyOrBlank(path)) {
                errors.add("Required human_input artifact is empty: " + artifact.path());
                continue;
            }
            String currentChecksum = workspaceFs.fileChecksumOrNull(path);
            String previousChecksum = checksumBeforeEdit.get(
                    artifactCompositeKey(artifact.artifactKey(), artifact.path(), artifact.scope())
            );
            if (previousChecksum != null && previousChecksum.equals(currentChecksum)) {
                errors.add("Required human_input artifact was not modified: " + artifact.path());
            }
        }
        return errors;
    }

    public void validateSubmittedArtifact(SubmittedArtifact artifact) {
        if (artifact == null) {
            throw new ValidationException("artifact entry is required");
        }
        if (artifact.artifactKey() == null || artifact.artifactKey().isBlank()) {
            throw new ValidationException("artifact_key is required");
        }
        if (artifact.path() == null || artifact.path().isBlank()) {
            throw new ValidationException("path is required");
        }
        if (artifact.scope() == null || artifact.scope().isBlank()) {
            throw new ValidationException("scope is required");
        }
        if (artifact.contentBase64() == null || artifact.contentBase64().isBlank()) {
            throw new ValidationException("content_base64 is required");
        }
    }

    public byte[] decodeBase64(String value) {
        try {
            return Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Invalid content_base64");
        }
    }

    public void recordArtifactVersion(
            RunEntity run,
            String nodeId,
            String artifactKey,
            Path path,
            ArtifactScope scope,
            ArtifactKind kind,
            Integer explicitSizeBytes
    ) {
        long size = explicitSizeBytes == null ? workspaceFs.fileSize(path) : explicitSizeBytes.longValue();
        runtimeStepTxService.recordArtifactVersion(
                run.getId(),
                nodeId,
                artifactKey,
                path.toString(),
                scope,
                kind,
                workspaceFs.fileChecksumOrNull(path),
                size
        );
    }

    private boolean isFileEmptyOrBlank(Path path) {
        try {
            if (!workspacePort.exists(path) || workspacePort.isDirectory(path)) {
                return true;
            }
            long size = workspacePort.size(path);
            if (size == 0) {
                return true;
            }
            if (size > 1_048_576) {
                return false;
            }
            String content = workspacePort.readString(path, StandardCharsets.UTF_8);
            return content.trim().isEmpty();
        } catch (IOException ex) {
            return true;
        }
    }

    private String artifactCompositeKey(String artifactKey, String path, String scope) {
        String key = artifactKey == null ? "" : artifactKey.trim().isEmpty() ? "" : artifactKey.trim();
        String p = path == null ? "" : path.trim().isEmpty() ? "" : path.trim();
        return String.join("::", key, p, artifactPathResolver.defaultScope(scope));
    }
}
