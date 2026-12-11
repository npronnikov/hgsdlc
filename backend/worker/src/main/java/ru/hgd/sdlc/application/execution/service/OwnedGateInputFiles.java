package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.command.OwnedGateInputCommand.FileRef;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputState.BlockedCommand;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputState.PendingInput;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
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

@Service
@RequiredArgsConstructor
public class OwnedGateInputFiles {
    private final OwnedGateInputRepository inputs;
    private final ArtifactPathResolver artifactPaths;
    private final WorkspacePort workspace;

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
            result.add(new InputFile(ref, path, bytes.content()));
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
                    && ref.targetScope().equals(item.path("target_scope").asText("run"))
                    && Objects.equals(ref.repositoryAlias(), item.path("repository_alias").asText(null))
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
        String scope = snapshot.path("target_scope").asText("run");
        String alias = snapshot.path("repository_alias").asText(null);
        Path path;
        if ("project".equals(scope)) {
            var repository = artifactPaths.resolveProjectArtifactPath(input.run(), declared);
            if (!Objects.equals(alias, repository.repoSlug())) {
                throw invalidFiles(input);
            }
            path = repository.absolutePath();
        } else if ("run".equals(scope) && alias == null) {
            path = artifactPaths.resolveProducedArtifactPath(input.run(), input.attempt(), "run", declared);
        } else {
            throw invalidFiles(input);
        }
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.startsWith(root) || normalized.equals(root)
                || !root.resolve(snapshot.path("workspace_path").asText()).normalize().equals(normalized)) {
            throw invalidFiles(input);
        }
        return normalized;
    }

    String checksum(Path root, Path file) throws IOException {
        try {
            return workspace.checksumFileSecurely(root, file);
        } catch (NoSuchFileException missing) {
            return null;
        }
    }

    String status(FileRef ref, String currentSha) {
        if (ref.sha256().equals(currentSha)) {
            return "APPLIED";
        }
        return Objects.equals(ref.expectedPreviousSha(), currentSha) ? "PENDING" : "CONFLICT";
    }

    record InputFile(FileRef ref, Path path, byte[] content) {}

}
