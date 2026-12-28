package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

@Component
public class GateSubmissionValidator {

    private final WorkspacePort workspacePort;
    private final WorkspaceFs workspaceFs;
    private final ArtifactPathResolver artifactPathResolver;
    private final HumanInputArtifactResolver humanInputArtifactResolver;
    private final AuditTxService auditTxService;

    public GateSubmissionValidator(
            WorkspacePort workspacePort,
            WorkspaceFs workspaceFs,
            ArtifactPathResolver artifactPathResolver,
            HumanInputArtifactResolver humanInputArtifactResolver,
            AuditTxService auditTxService
    ) {
        this.workspacePort = workspacePort;
        this.workspaceFs = workspaceFs;
        this.artifactPathResolver = artifactPathResolver;
        this.humanInputArtifactResolver = humanInputArtifactResolver;
        this.auditTxService = auditTxService;
    }

    public List<String> applyAndValidateHumanInputSubmission(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            List<SubmittedArtifact> submittedArtifacts
    ) {
        List<HumanInputEditableArtifact> allowedArtifacts = humanInputArtifactResolver.resolve(run, node, execution);
        Map<String, HumanInputEditableArtifact> allowedByComposite = new LinkedHashMap<>();
        for (HumanInputEditableArtifact allowed : allowedArtifacts) {
            allowedByComposite.put(artifactCompositeKey(allowed.artifactKey(), allowed.path(), allowed.scope()), allowed);
        }
        if (allowedByComposite.isEmpty()) {
            throw new ValidationException("human_input has no modifiable artifacts in execution_context");
        }

        Map<String, String> checksumBeforeEdit = new LinkedHashMap<>();
        for (HumanInputEditableArtifact allowed : allowedArtifacts) {
            Path outputPath = resolveEditablePath(run, execution, allowed.path());
            checksumBeforeEdit.put(
                    artifactCompositeKey(allowed.artifactKey(), allowed.path(), allowed.scope()),
                    workspaceFs.fileChecksumOrNull(outputPath)
            );
        }

        for (SubmittedArtifact artifact : submittedArtifacts) {
            validateSubmittedArtifact(artifact);
            HumanInputEditableArtifact expected = allowedByComposite.get(
                    artifactCompositeKey(artifact.artifactKey(), artifact.path(), artifact.scope())
            );
            if (expected == null) {
                throw new ValidationException("Submitted artifact is not allowed for this human_input gate: "
                        + artifact.artifactKey() + " (" + artifact.path() + ")");
            }
            byte[] content = decodeBase64(artifact.contentBase64());
            Path path = resolveEditablePath(run, execution, expected.path());
            workspaceFs.writeFile(path, content);
            recordArtifactVersion(
                    run,
                    execution,
                    node.getId(),
                    expected.artifactKey(),
                    path,
                    artifactPathResolver.toArtifactScope(expected.scope()),
                    ArtifactKind.HUMAN_INPUT,
                    content.length
            );
        }
        return validateHumanInputOutputs(run, execution, allowedArtifacts, checksumBeforeEdit);
    }

    public List<String> validateHumanInputOutputs(
            RunEntity run,
            NodeExecutionEntity execution,
            List<HumanInputEditableArtifact> allowedArtifacts,
            Map<String, String> checksumBeforeEdit
    ) {
        return validateHumanInputOutputs(allowedArtifacts, checksumBeforeEdit,
                artifact -> resolveEditablePath(run, execution, artifact.path()));
    }

    public List<String> validateFrozenHumanInputOutputs(List<HumanInputEditableArtifact> allowedArtifacts,
            Map<String, String> checksumBeforeEdit, Map<String, Path> targets) {
        return validateHumanInputOutputs(allowedArtifacts, checksumBeforeEdit,
                artifact -> targets.get(artifactCompositeKey(artifact.artifactKey(), artifact.path(), artifact.scope())));
    }

    private List<String> validateHumanInputOutputs(List<HumanInputEditableArtifact> allowedArtifacts,
            Map<String, String> checksumBeforeEdit, Function<HumanInputEditableArtifact, Path> targetPath) {
        List<String> errors = new ArrayList<>();
        for (HumanInputEditableArtifact artifact : allowedArtifacts) {
            if (!artifact.required()) {
                continue;
            }
            Path path = targetPath.apply(artifact);
            if (path == null || !workspacePort.exists(path) || workspacePort.isDirectory(path)) {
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

    private Path resolveEditablePath(RunEntity run, NodeExecutionEntity execution, String artifactPath) {
        return artifactPathResolver.resolveProducedArtifactPath(run, execution, "run", artifactPath);
    }

    public void validateSubmittedArtifact(SubmittedArtifact artifact) {
        GateInputArtifactValidation.validateSubmittedArtifact(artifact);
    }

    public byte[] decodeBase64(String value) {
        return GateInputArtifactValidation.decodeBase64(value);
    }

    public void recordArtifactVersion(
            RunEntity run,
            NodeExecutionEntity execution,
            String nodeId,
            String artifactKey,
            Path path,
            ArtifactScope scope,
            ArtifactKind kind,
            Integer explicitSizeBytes
    ) {
        long size = explicitSizeBytes == null ? workspaceFs.fileSize(path) : explicitSizeBytes.longValue();
        String checksum = workspaceFs.fileChecksumOrNull(path);
        if (run.usesPerAttemptCheckpoints()) {
            auditTxService.recordArtifactVersion(
                    run.getId(), execution.getId(), nodeId, artifactKey, path.toString(), scope, kind, checksum, size);
        } else {
            auditTxService.recordArtifactVersion(
                    run.getId(), nodeId, artifactKey, path.toString(), scope, kind, checksum, size);
        }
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

    public String artifactCompositeKey(String artifactKey, String path, String scope) {
        return artifactPathResolver.artifactCompositeKey(artifactKey, path, scope);
    }
}
