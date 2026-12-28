package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.command.OwnedGateInputCommand.FileRef;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputState.BlockedCommand;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputState.PendingInput;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OwnedGateInputFiles {
    private final OwnedGateInputRepository inputs;
    private final ArtifactPathResolver artifactPaths;
    private final WorkspacePort workspace;
    private final ObjectMapper objectMapper;
    private final ExecutionArtifactVersionRepository artifactVersions;
    private final ExecutionNodeExecutionRepository attempts;

    List<InputFile> bindFiles(PendingInput input, Map<String, Path> targets) {
        var command = input.command();
        var stored = inputs.findFiles(command.runId(), command.gateId(), command.commandId());
        if (stored.size() != command.files().size()) {
            throw invalidFiles(input);
        }
        var result = new ArrayList<InputFile>();
        var paths = new HashSet<Path>();
        for (int i = 0; i < stored.size(); i++) {
            var ref = command.files().get(i);
            var bytes = stored.get(i);
            var snapshot = snapshotFile(input, ref);
            if (ref.fileNo() != i || bytes.fileNo() != i || !Objects.equals(ref.sha256(), ChecksumUtil.sha256(bytes.content()))
                    || !Objects.equals(ref.expectedPreviousSha(), snapshot.path("expected_previous_sha").asText(null))) {
                throw invalidFiles(input);
            }
            Path path = targets.get(artifactPaths.artifactCompositeKey(ref.artifactKey(), ref.path(), ref.scope()));
            if (path == null || !path.getFileName().toString().equals(bytes.name()) || !paths.add(path)) {
                throw invalidFiles(input);
            }
            byte[] content = bytes.content();
            byte[] output = compactForm(ref, content);
            result.add(new InputFile(ref, path, content, output,
                    output == content ? ref.sha256() : ChecksumUtil.sha256(output)));
        }
        return result;
    }

    private JsonNode snapshotFile(PendingInput input, FileRef ref) {
        if (ref == null || !"run".equals(ref.scope()) || ref.workspacePath() == null) {
            throw invalidFiles(input);
        }
        for (var item : input.payload().path("human_input_artifacts")) {
            if (Objects.equals(ref.artifactKey(), item.path("artifact_key").asText())
                    && Objects.equals(ref.path(), item.path("path").asText())
                    && ref.scope().equals(item.path("scope").asText())
                    && ref.workspacePath().equals(item.path("workspace_path").asText())
                    && item.has("expected_previous_sha")) {
                return item;
            }
        }
        throw invalidFiles(input);
    }

    private BlockedCommand invalidFiles(PendingInput input) {
        return new BlockedCommand(input.command().commandId().toString(), "INVALID_GATE_INPUT_FILES");
    }

    Map<String, Path> frozenTargets(Path workspaceRoot, PendingInput input) {
        var result = new LinkedHashMap<String, Path>();
        Path root = workspaceRoot.toAbsolutePath().normalize();
        for (var artifact : input.payload().path("human_input_artifacts")) {
            result.put(artifactPaths.artifactCompositeKey(artifact.path("artifact_key").asText(),
                            artifact.path("path").asText(), artifact.path("scope").asText()),
                    resolveFrozenTarget(root, input, artifact));
        }
        return result;
    }

    private Path resolveFrozenTarget(Path root, PendingInput input, JsonNode snapshot) {
        String declared = snapshot.path("path").asText();
        if (!"run".equals(snapshot.path("scope").asText()) || declared.isBlank()) {
            throw invalidFiles(input);
        }
        Path path = artifactPaths.resolveProducedArtifactPath(input.run(), input.attempt(), "run", declared);
        Path normalized = path.toAbsolutePath().normalize();
        Path relative = Path.of(snapshot.path("workspace_path").asText());
        if (relative.isAbsolute() || !relative.normalize().equals(relative)
                || !normalized.startsWith(root.resolve(".hgsdlc/nodes"))
                || !root.resolve(relative).equals(normalized)) {
            throw invalidFiles(input);
        }
        return normalized;
    }

    private byte[] compactForm(FileRef ref, byte[] content) {
        if (!ref.path().endsWith(".json") || Objects.equals(ref.sha256(), ref.expectedPreviousSha())) {
            return content;
        }
        try {
            JsonNode form = objectMapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                            DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                    .readTree(content);
            if (form == null || !form.isObject() || !"human-form".equals(form.path("kind").textValue())
                    || !form.path("fields").isArray()) {
                return content;
            }
            var result = objectMapper.createArrayNode();
            for (var field : form.path("fields")) {
                String question = field.path("label").textValue();
                if (question == null || question.isEmpty()) {
                    question = field.path("id").textValue();
                }
                if (question == null || question.isEmpty()) {
                    return content;
                }
                var pair = result.addObject().put("question", question);
                pair.set("answer", field.get("value"));
            }
            return objectMapper.writeValueAsBytes(result);
        } catch (IOException invalidJson) {
            return content;
        }
    }

    List<RecoveryFile> recoveryFiles(Path root, PendingInput input, Map<String, Path> targets) throws IOException {
        var result = new ArrayList<RecoveryFile>();
        for (var artifact : input.payload().path("human_input_artifacts")) {
            String artifactKey = artifact.path("artifact_key").asText();
            String declared = artifact.path("path").asText();
            Path target = targets.get(artifactPaths.artifactCompositeKey(artifactKey, declared, "run"));
            String sourceNodeId = artifact.path("source_node_id").asText();
            String versionId = artifact.path("source_artifact_version_id").asText(null);
            String sourcePath = artifact.path("source_path").asText(null);
            if (target == null || versionId == null || sourcePath == null) {
                throw new IOException("Gate input source is unavailable");
            }
            var version = artifactVersions.findById(UUID.fromString(versionId))
                    .orElseThrow(() -> new IOException("Gate input source version is unavailable"));
            Path source = Path.of(sourcePath).toAbsolutePath().normalize();
            if (!input.run().getId().equals(version.getRunId()) || !sourceNodeId.equals(version.getNodeId())
                    || !artifactKey.equals(version.getArtifactKey()) || version.getScope() != ArtifactScope.RUN
                    || !source.equals(Path.of(version.getPath()).toAbsolutePath().normalize())
                    || source.equals(target) || version.getChecksum() == null) {
                throw invalidFiles(input);
            }
            var sourceAttempt = attempts.findByIdAndRunId(version.getNodeExecutionId(), input.run().getId())
                    .filter(attempt -> sourceNodeId.equals(attempt.getNodeId()))
                    .orElseThrow(() -> new IOException("Gate input source attempt is unavailable"));
            Path expectedSource = artifactPaths.resolveProducedArtifactPath(input.run(), sourceAttempt, "run", declared)
                    .toAbsolutePath().normalize();
            if (!source.equals(expectedSource) || sourceAttempt.getId().equals(input.attempt().getId())) {
                throw invalidFiles(input);
            }
            if (!version.getChecksum().equals(artifact.path("expected_previous_sha").asText(null))) {
                throw new IOException("Gate input source differs from the frozen original");
            }
            var bytes = workspace.readFileSecurely(root, source,
                    version.getSizeBytes() == null ? Long.MAX_VALUE : version.getSizeBytes());
            if (bytes.size() != bytes.content().length || !version.getChecksum().equals(ChecksumUtil.sha256(bytes.content()))) {
                throw new IOException("Gate input source no longer matches its artifact version");
            }
            result.add(new RecoveryFile(artifact.path("workspace_path").asText(), target, bytes.content(),
                    version.getChecksum()));
        }
        return result;
    }

    String checksum(Path root, Path file) throws IOException {
        try {
            return workspace.checksumFileSecurely(root, file);
        } catch (NoSuchFileException missing) {
            return null;
        }
    }

    String status(InputFile file, String currentSha) {
        if (file.ref().sha256().equals(currentSha) || file.resultSha().equals(currentSha)) {
            return "APPLIED";
        }
        return Objects.equals(file.ref().expectedPreviousSha(), currentSha) ? "PENDING" : "CONFLICT";
    }

    record InputFile(FileRef ref, Path path, byte[] content, byte[] result, String resultSha) {
        boolean transformed() {
            return !ref.sha256().equals(resultSha);
        }
    }

    record RecoveryFile(String workspacePath, Path path, byte[] content, String sha256) {}

}
