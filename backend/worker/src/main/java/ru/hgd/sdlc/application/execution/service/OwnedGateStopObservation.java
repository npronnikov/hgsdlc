package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputFiles.InputFile;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputState.BlockedCommand;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer.FileObservation;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer.StoppedInput;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OwnedGateStopObservation {
    private final OwnedGateInputRepository inputs;
    private final OwnedGateInputState inputState;
    private final OwnedGateInputFiles inputFiles;
    private final RunWorkspacePaths workspacePaths;

    /** Invoked after Stop has drained process groups and writers, before committing CANCELLED. */
    @Transactional(propagation = Propagation.NEVER)
    public Optional<StoppedInput> observeForStop(RunWork work) {
        return inputs.pendingGateId(work.runId()).map(gateId -> observeStoppingInput(work, gateId));
    }

    private StoppedInput observeStoppingInput(RunWork work, UUID gateId) {
        String commandId = null;
        try {
            var input = inputState.readForStop(work, gateId);
            commandId = input.command().commandId().toString();
            Path root = workspacePaths.resolveRunWorkspaceRoot(input.run());
            List<InputFile> files = inputFiles.bindFiles(input, inputFiles.frozenTargets(root, input));
            var observations = observeAfterStop(root, files);
            boolean incomplete = observations.stream().anyMatch(file -> "UNKNOWN".equals(file.status()));
            return new StoppedInput(gateId, commandId, observations,
                    incomplete ? "GATE_INPUT_OUTCOMES_UNAVAILABLE" : null);
        } catch (BlockedCommand blocked) {
            return new StoppedInput(gateId, blocked.commandId(), List.of(), blocked.code());
        } catch (ConflictException unavailable) {
            return new StoppedInput(gateId, commandId, List.of(), "GATE_INPUT_OUTCOMES_UNAVAILABLE");
        }
    }

    private List<FileObservation> observeAfterStop(Path root, List<InputFile> files) {
        var result = new ArrayList<FileObservation>();
        for (var file : files) {
            String path = file.ref().workspacePath();
            try {
                String sha = inputFiles.checksum(root, file.path());
                result.add(new FileObservation(path, sha, inputFiles.status(file.ref(), sha), null));
            } catch (IOException unavailable) {
                result.add(new FileObservation(path, null, "UNKNOWN", null));
            }
        }
        return result;
    }

}
