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
                return StepResult.confirmed(transitions.returnToGate(work, input.command(), "CONFLICT",
                        observeAll(root, files, true), List.of()), StepResult.WAITING_FOR_GATE);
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
                        return StepResult.NO_CONFIRMED_ADVANCE;
                    }
                    var file = entry.file();
                    switch (inputFiles.status(file.ref(), inputFiles.checksum(root, file.path()))) {
                        case "APPLIED" -> { }
                        case "PENDING" -> {
                            entry.write().replace();
                            if (!file.ref().sha256().equals(inputFiles.checksum(root, file.path()))) {
                                throw new IOException("Cannot confirm accepted input file after replacement");
                            }
                        }
                        default -> {
                            return StepResult.confirmed(transitions.returnToGate(work, input.command(), "CONFLICT",
                                    observeAll(root, files, true), List.of()), StepResult.WAITING_FOR_GATE);
                        }
                    }
                }
            }

            var observed = observeAll(root, files, false);
            if (observed.stream().anyMatch(file -> !"APPLIED".equals(file.status()))) {
                return StepResult.confirmed(transitions.returnToGate(work, input.command(), "CONFLICT",
                        observeAll(root, files, true), List.of()), StepResult.WAITING_FOR_GATE);
            }
            if (!transitions.isCurrent(work, gateId)) {
                return StepResult.NO_CONFIRMED_ADVANCE;
            }
            List<String> errors = validator.validateFrozenHumanInputOutputs(allowed, previousChecksums(input), targets);
            if (!errors.isEmpty()) {
                return StepResult.confirmed(transitions.returnToGate(work, input.command(), "INVALID",
                        observeAll(root, files, true), errors), StepResult.WAITING_FOR_GATE);
            }
            return StepResult.confirmed(transitions.finishApplied(work, input.command(), files.stream()
                    .map(file -> new AppliedFile(file.ref().artifactKey(), file.path(),
                            file.ref().sha256(), file.content().length)).toList()), StepResult.GATE_DECISION_APPLIED);
        } catch (BlockedCommand blocked) {
            transitions.reportBlocked(work, gateId, blocked);
            return StepResult.NO_CONFIRMED_ADVANCE;
        } catch (IOException failure) {
            throw new UncheckedIOException("Failed to apply pending Gate input", failure);
        }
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
            String preview = null;
            String sha;
            if (includePreview) {
                try {
                    var bytes = workspace.readFileSecurely(root, file.path(), PREVIEW_LIMIT);
                    if (bytes.size() <= PREVIEW_LIMIT) {
                        preview = new String(bytes.content(), StandardCharsets.UTF_8);
                        sha = ChecksumUtil.sha256(bytes.content());
                    } else {
                        sha = inputFiles.checksum(root, file.path());
                    }
                } catch (NoSuchFileException missing) {
                    sha = null;
                }
            } else {
                sha = inputFiles.checksum(root, file.path());
            }
            result.add(new FileObservation(file.ref().workspacePath(), sha, inputFiles.status(file.ref(), sha), preview));
        }
        return result;
    }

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
