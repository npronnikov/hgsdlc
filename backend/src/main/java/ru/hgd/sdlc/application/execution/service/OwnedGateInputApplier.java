package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.OwnedGateInputCommand.FileRef;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputTransitions.AppliedFile;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputTransitions.BlockedCommand;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputTransitions.FileObservation;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputTransitions.PendingInput;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.GateSubmissionValidator;
import ru.hgd.sdlc.application.execution.support.HumanInputArtifactResolver;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort.PreparedAtomicWrite;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OwnedGateInputApplier {
    private static final long PREVIEW_LIMIT = 512_000;
    private final OwnedGateInputRepository inputs;
    private final OwnedGateInputTransitions transitions;
    private final RunWorkflowLockService workflowLocks;
    private final RunWorkspacePaths workspacePaths;
    private final ArtifactPathResolver artifactPaths;
    private final HumanInputArtifactResolver editableArtifacts;
    private final GateSubmissionValidator validator;
    private final WorkspacePort workspace;

    /** Called with an owner's writer registration. No DB transaction spans workspace I/O. */
    @Transactional(propagation = Propagation.NEVER)
    public Optional<Boolean> applyIfPending(RunWork work) {
        return inputs.pendingGateId(work.runId()).map(gateId ->
                workflowLocks.withLock(work.runId(), () -> apply(work, gateId)));
    }

    private boolean apply(RunWork work, UUID gateId) {
        try {
            var pending = transitions.read(work, gateId);
            if (pending.isEmpty()) {
                return false;
            }
            var input = pending.get();
            Path root = workspacePaths.resolveRunWorkspaceRoot(input.run());
            List<InputFile> files = bindFiles(root, input);
            var prior = observeAll(root, files, false);
            if (prior.stream().anyMatch(file -> "CONFLICT".equals(file.status()))) {
                return transitions.returnToGate(work, input.command(), "CONFLICT", observeAll(root, files, true), List.of());
            }
            try (var replacements = new Replacements()) {
                for (int i = 0; i < files.size(); i++) {
                    if ("PENDING".equals(prior.get(i).status())) {
                        var file = files.get(i);
                        replacements.add(file, workspace.prepareAtomicWrite(file.path(), file.content()));
                    }
                }
                for (var entry : replacements.entries) {
                    if (!transitions.isCurrent(work, gateId)) {
                        return false;
                    }
                    var file = entry.file();
                    switch (status(file.ref(), checksum(root, file.path()))) {
                        case "APPLIED" -> { }
                        case "PENDING" -> {
                            entry.write().replace();
                            if (!file.ref().sha256().equals(checksum(root, file.path()))) {
                                throw new IOException("Cannot confirm accepted input file after replacement");
                            }
                        }
                        default -> {
                            return transitions.returnToGate(work, input.command(), "CONFLICT",
                                    observeAll(root, files, true), List.of());
                        }
                    }
                }
            }

            var observed = observeAll(root, files, false);
            if (observed.stream().anyMatch(file -> !"APPLIED".equals(file.status()))) {
                return transitions.returnToGate(work, input.command(), "CONFLICT", observeAll(root, files, true), List.of());
            }
            if (!transitions.isCurrent(work, gateId)) {
                return false;
            }
            var allowed = editableArtifacts.resolve(input.run(), input.node(), input.attempt());
            List<String> errors = validator.validateHumanInputOutputs(input.run(), input.attempt(), allowed,
                    previousChecksums(input));
            if (!errors.isEmpty()) {
                return transitions.returnToGate(work, input.command(), "INVALID", observeAll(root, files, true), errors);
            }
            return transitions.finishApplied(work, input.command(), files.stream()
                    .map(file -> new AppliedFile(file.ref().artifactKey(), file.path(),
                            file.ref().sha256(), file.content().length)).toList());
        } catch (BlockedCommand blocked) {
            transitions.reportBlocked(work, gateId, blocked);
            return false;
        } catch (IOException failure) {
            throw new UncheckedIOException("Failed to apply pending Gate input", failure);
        }
    }

    private List<InputFile> bindFiles(Path workspaceRoot, PendingInput input) {
        var command = input.command();
        var stored = inputs.findFiles(command.runId(), command.gateId(), command.commandId());
        if (stored.size() != command.files().size()) {
            throw invalidFiles(input);
        }
        var result = new ArrayList<InputFile>();
        var paths = new HashSet<Path>();
        Path root = workspaceRoot.toAbsolutePath().normalize();
        for (int i = 0; i < stored.size(); i++) {
            var ref = command.files().get(i);
            var bytes = stored.get(i);
            var snapshot = snapshotFile(input, ref);
            if (ref.fileNo() != i || bytes.fileNo() != i || !Objects.equals(ref.sha256(), ChecksumUtil.sha256(bytes.content()))
                    || !Objects.equals(ref.expectedPreviousSha(), snapshot.path("expected_previous_sha").asText(null))) {
                throw invalidFiles(input);
            }
            Path path = artifactPaths.resolveProducedArtifactPath(input.run(), input.attempt(), "run", ref.path())
                    .toAbsolutePath().normalize();
            if (!path.startsWith(root) || !root.resolve(ref.workspacePath()).normalize().equals(path)
                    || !path.getFileName().toString().equals(bytes.name()) || !paths.add(path)) {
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
                    && item.has("expected_previous_sha")) {
                return item;
            }
        }
        throw invalidFiles(input);
    }

    private BlockedCommand invalidFiles(PendingInput input) {
        return new BlockedCommand(input.command().commandId().toString(), "INVALID_GATE_INPUT_FILES");
    }

    private Map<String, String> previousChecksums(PendingInput input) {
        var result = new LinkedHashMap<String, String>();
        for (var artifact : input.payload().path("human_input_artifacts")) {
            result.put(validator.artifactCompositeKey(artifact.path("artifact_key").asText(),
                            artifact.path("path").asText(), artifact.path("scope").asText()),
                    artifact.path("expected_previous_sha").asText(null));
        }
        return result;
    }

    private List<FileObservation> observeAll(Path root, List<InputFile> files, boolean includePreview) throws IOException {
        var result = new ArrayList<FileObservation>();
        for (var file : files) {
            String sha = checksum(root, file.path());
            String preview = null;
            if (includePreview && sha != null) {
                try {
                    var bytes = workspace.readFileSecurely(root, file.path(), PREVIEW_LIMIT);
                    if (bytes.size() <= PREVIEW_LIMIT) {
                        preview = new String(bytes.content(), StandardCharsets.UTF_8);
                    }
                } catch (NoSuchFileException missing) {
                    sha = null;
                }
            }
            result.add(new FileObservation(file.ref().workspacePath(), sha, status(file.ref(), sha), preview));
        }
        return result;
    }

    private String checksum(Path root, Path file) throws IOException {
        try {
            return workspace.checksumFileSecurely(root, file);
        } catch (NoSuchFileException missing) {
            return null;
        }
    }

    private String status(FileRef ref, String currentSha) {
        if (ref.sha256().equals(currentSha)) {
            return "APPLIED";
        }
        return Objects.equals(ref.expectedPreviousSha(), currentSha) ? "PENDING" : "CONFLICT";
    }

    private record InputFile(FileRef ref, Path path, byte[] content) {}

    private record Replacement(InputFile file, PreparedAtomicWrite write) {}

    private static final class Replacements implements AutoCloseable {
        private final List<Replacement> entries = new ArrayList<>();

        void add(InputFile file, PreparedAtomicWrite write) {
            entries.add(new Replacement(file, write));
        }

        @Override
        public void close() throws IOException {
            IOException failed = null;
            for (var entry : entries) {
                try {
                    entry.write().close();
                } catch (IOException failure) {
                    if (failed == null) {
                        failed = failure;
                    } else {
                        failed.addSuppressed(failure);
                    }
                }
            }
            if (failed != null) {
                throw failed;
            }
        }
    }
}
