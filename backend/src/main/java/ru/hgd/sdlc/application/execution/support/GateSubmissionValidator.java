package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.command.SubmittedArtifact;
import ru.hgd.sdlc.application.execution.result.HumanInputEditableArtifact;
import ru.hgd.sdlc.application.execution.service.RunStepService;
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
            Path outputPath = resolveEditablePath(run, execution, allowed.path(), allowed.scope());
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
            Path path = resolveEditablePath(run, execution, expected.path(), expected.scope());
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
                artifact -> resolveEditablePath(run, execution, artifact.path(), artifact.scope()));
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

    public OwnedInputTarget resolveOwnedInputTarget(RunEntity run, NodeExecutionEntity execution,
            HumanInputEditableArtifact artifact) {
        Path selected = resolveEditablePath(run, execution, artifact.path(), artifact.scope());
        Path runPath = artifactPathResolver.resolveProducedArtifactPath(run, execution, "run", artifact.path());
        if (selected.equals(runPath)) {
            return new OwnedInputTarget(selected, "run", null);
        }
        var repository = artifactPathResolver.resolveProjectArtifactPath(run, artifact.path());
        if (!selected.equals(repository.absolutePath())) {
            throw new ValidationException("Editable input does not match the repository path");
        }
        return new OwnedInputTarget(selected, "project", repository.repoSlug());
    }

    public record OwnedInputTarget(Path path, String scope, String repositoryAlias) {}

    // Куда читать/писать правку human_input. Если нода реально создала файл в воркспейсе
    // (project-путь существует) — правим ЕГО: правка видна в диффе гейта и downstream-ноде,
    // работающей в воркспейсе. Если реального файла нет (артефакт только ОБЪЯВЛЕН → ArtifactMaterializer
    // положил манифест в run-scope стейджинг) — пишем в объявленный scope, сохраняя прежнее поведение
    // и не ломая declaration-only флоу. Declared scope у артефакта остаётся run (требование FlowValidator).
    private Path resolveEditablePath(RunEntity run, NodeExecutionEntity execution, String artifactPath, String declaredScope) {
        if ("project".equals(artifactPathResolver.defaultScope(declaredScope))) {
            return artifactPathResolver.resolveProducedArtifactPath(run, execution, "project", artifactPath);
        }
        try {
            Path real = artifactPathResolver.resolveProducedArtifactPath(run, execution, "project", artifactPath);
            if (workspacePort.exists(real) && !workspacePort.isDirectory(real)) {
                return real;
            }
        } catch (RunStepService.NodeFailureException ignored) {
            // Run-scoped human_input artifacts may be bare paths even in multi-repo runs.
            // A failed project probe just means there is no unambiguous project file to edit.
        }
        return artifactPathResolver.resolveProducedArtifactPath(run, execution, declaredScope, artifactPath);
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
        String key = artifactKey == null ? "" : artifactKey.trim().isEmpty() ? "" : artifactKey.trim();
        String p = path == null ? "" : path.trim().isEmpty() ? "" : path.trim();
        return String.join("::", key, p, artifactPathResolver.defaultScope(scope));
    }
}
