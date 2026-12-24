package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.result.StepResult;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputTransitions.AppliedFile;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputFiles.InputFile;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputState.BlockedCommand;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer.FileObservation;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputState.PendingInput;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    private final OwnedGateInputFiles inputFiles;
    private final HumanInputArtifactResolver editableArtifacts;
    private final GateSubmissionValidator validator;
    private final WorkspacePort workspace;

    /** Called with an owner's writer registration. No DB transaction spans workspace I/O.
     * A confirmed return to the Gate ends the tick even if a new submission arrives immediately. */
    @Transactional(propagation = Propagation.NEVER)
    public Optional<StepResult> applyIfPending(RunWork work) {
        return inputs.pendingGateId(work.runId()).map(gateId ->
                workflowLocks.withLock(work.runId(), () -> apply(work, gateId)));
    }

    private StepResult apply(RunWork work, UUID gateId) {
        try {
            var pending = transitions.read(work, gateId);
            if (pending.isEmpty()) {
                return StepResult.NO_CONFIRMED_ADVANCE;
            }
            var input = pending.get();
            Path root = workspacePaths.resolveRunWorkspaceRoot(input.run());
            var targets = inputFiles.frozenTargets(root, input);
            List<InputFile> files = inputFiles.bindFiles(input, targets);
            var allowed = editableArtifacts.resolve(input.run(), input.node(), input.attempt());
            var prior = observeAll(root, files, false);
            if (prior.stream().anyMatch(file -> "CONFLICT".equals(file.status()))) {
                return restoreAndReturn(work, input, root, targets, files, "CONFLICT", List.of());
            }
            try (var replacements = new Replacements()) {
                for (int i = 0; i < files.size(); i++) {
                    var file = files.get(i);
                    if (!file.ref().sha256().equals(prior.get(i).sha256())) {
                        replacements.add(file, workspace.prepareAtomicWrite(file.path(), file.content()));
                    }
                }
                for (var entry : replacements.entries) {
                    if (!transitions.isCurrent(work, gateId)) {
                        return StepResult.NO_CONFIRMED_ADVANCE;
                    }
                    var file = entry.file();
                    String sha = inputFiles.checksum(root, file.path());
                    if (file.ref().sha256().equals(sha)) {
                        continue;
                    }
                    if ("CONFLICT".equals(inputFiles.status(file, sha))) {
                        return restoreAndReturn(work, input, root, targets, files, "CONFLICT", List.of());
                    }
                    replaceAndConfirm(root, file.path(), entry.write(), file.ref().sha256());
                }
            }

            if (!matchesFiles(root, files, false)) {
                return restoreAndReturn(work, input, root, targets, files, "CONFLICT", List.of());
            }
            if (!transitions.isCurrent(work, gateId)) {
                return StepResult.NO_CONFIRMED_ADVANCE;
            }
            List<String> errors = validator.validateFrozenHumanInputOutputs(allowed, previousChecksums(input), targets);
            if (!errors.isEmpty()) {
                return restoreAndReturn(work, input, root, targets, files, "INVALID", errors);
            }
            try (var replacements = new Replacements()) {
                for (var file : files) {
                    if (file.transformed()) {
                        replacements.add(file, workspace.prepareAtomicWrite(file.path(), file.result()));
                    }
                }
                for (var entry : replacements.entries) {
                    if (!transitions.isCurrent(work, gateId)) {
                        return StepResult.NO_CONFIRMED_ADVANCE;
                    }
                    var file = entry.file();
                    String sha = inputFiles.checksum(root, file.path());
                    if (file.resultSha().equals(sha)) {
                        continue;
                    }
                    if (!file.ref().sha256().equals(sha)) {
                        return restoreAndReturn(work, input, root, targets, files, "CONFLICT", List.of());
                    }
                    replaceAndConfirm(root, file.path(), entry.write(), file.resultSha());
                }
            }
            if (!matchesFiles(root, files, true)) {
                return restoreAndReturn(work, input, root, targets, files, "CONFLICT", List.of());
            }
            return StepResult.confirmed(transitions.finishApplied(work, input.command(), files.stream()
                    .map(file -> new AppliedFile(file.ref().artifactKey(), file.path(),
                            file.resultSha(), file.result().length)).toList()), StepResult.GATE_DECISION_APPLIED);
        } catch (BlockedCommand blocked) {
            transitions.reportBlocked(work, gateId, blocked);
            return StepResult.NO_CONFIRMED_ADVANCE;
        } catch (IOException failure) {
            throw new UncheckedIOException("Failed to apply pending Gate input", failure);
        }
    }

    private boolean matchesFiles(Path root, List<InputFile> files, boolean result) throws IOException {
        for (var file : files) {
            String expected = result ? file.resultSha() : file.ref().sha256();
            if (!expected.equals(inputFiles.checksum(root, file.path()))) {
                return false;
            }
        }
        return true;
    }

    private void replaceAndConfirm(Path root, Path path, PreparedAtomicWrite write, String expectedSha) throws IOException {
        write.replace();
        if (!expectedSha.equals(inputFiles.checksum(root, path))) {
            throw new IOException("Cannot confirm Gate input file after replacement");
        }
    }

    private StepResult restoreAndReturn(RunWork work, PendingInput input, Path root, Map<String, Path> targets,
            List<InputFile> files, String outcome, List<String> errors) throws IOException {
        UUID gateId = input.gate().getId();
        if (!transitions.isCurrent(work, gateId)) {
            return StepResult.NO_CONFIRMED_ADVANCE;
        }
        var observations = observeAll(root, files, true);
        var originals = inputFiles.recoveryFiles(root, input, targets);
        for (var original : originals) {
            if (!transitions.isCurrent(work, gateId)) {
                return StepResult.NO_CONFIRMED_ADVANCE;
            }
            if (original.sha256().equals(inputFiles.checksum(root, original.path()))) {
                continue;
            }
            try (var write = workspace.prepareAtomicWrite(original.path(), original.content())) {
                if (!transitions.isCurrent(work, gateId)) {
                    return StepResult.NO_CONFIRMED_ADVANCE;
                }
                replaceAndConfirm(root, original.path(), write, original.sha256());
            }
        }
        var restored = new ArrayList<FileObservation>();
        for (var original : originals) {
            var actual = observeContent(root, original.path(), true);
            if (!original.sha256().equals(actual.sha256())) {
                throw new IOException("Cannot confirm restored Gate input file");
            }
            restored.add(new FileObservation(original.workspacePath(), actual.sha256(), "PENDING", actual.preview()));
        }
        return StepResult.confirmed(transitions.returnToGate(work, input.command(), outcome, observations, restored, errors),
                StepResult.WAITING_FOR_GATE);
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
            var observed = observeContent(root, file.path(), includePreview);
            result.add(new FileObservation(file.ref().workspacePath(), observed.sha256(),
                    inputFiles.status(file, observed.sha256()), observed.preview()));
        }
        return result;
    }

    private FileContent observeContent(Path root, Path path, boolean includePreview) throws IOException {
        if (includePreview) {
            try {
                var bytes = workspace.readFileSecurely(root, path, PREVIEW_LIMIT);
                if (bytes.size() <= PREVIEW_LIMIT) {
                    return new FileContent(ChecksumUtil.sha256(bytes.content()),
                            new String(bytes.content(), StandardCharsets.UTF_8));
                }
            } catch (NoSuchFileException missing) {
                return new FileContent(null, null);
            }
        }
        return new FileContent(inputFiles.checksum(root, path), null);
    }

    private record FileContent(String sha256, String preview) {}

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
