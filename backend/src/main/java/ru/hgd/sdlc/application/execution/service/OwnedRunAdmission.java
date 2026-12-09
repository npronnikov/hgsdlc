package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Installed by the owned runtime once its registry and shared settings are available. */
@RequiredArgsConstructor
public class OwnedRunAdmission {
    private final WorkerPlacementService placement;
    private final WorkerRegistryRepository registry;
    private final OwnedRunCreationRepository repository;
    private final RunWorkspacePaths paths;
    private final PlacementRequirements requirements;

    public Requirements preflight() {
        return requirements.current();
    }

    public Supplier<Consumer<RunEntity>> prepareInsert(Requirements preflight,
            List<RunUserFileService.PreparedUserFile> files) {
        var preparedFiles = List.copyOf(files);
        return () -> {
            var candidates = placement.lockCandidates(preflight.profileKey(), preflight.settingsRevision(),
                    preflight.heartbeatTimeout());
            return run -> insert(run, preflight, candidates, preparedFiles);
        };
    }

    private void insert(RunEntity run, Requirements preflight, List<WorkerRegistryRepository.Identity> candidates,
            List<RunUserFileService.PreparedUserFile> files) {
        if (!preflight.equals(requirements.current())) {
            throw new RunWorkerUnavailableException("Worker settings changed during launch preparation");
        }
        var owner = placement.selectLocked(candidates)
                .orElseThrow(() -> new RunWorkerUnavailableException("No compatible ready worker"));
        var registration = registry.findByWorkerId(owner.workerId()).orElseThrow().registration();
        run.setWorkspaceRoot(paths.resolveRunWorkspaceRoot(registration.workspaceRoot(), run.getId()).toString());
        repository.insertRun(run, owner.workerId());
        for (int ordinal = 0; ordinal < files.size(); ordinal++) {
            var file = files.get(ordinal);
            repository.insertLaunchFile(run.getId(), ordinal, file.name(), file.originalBytes());
        }
    }

    public interface PlacementRequirements {
        Requirements current();
    }

    public record Requirements(String profileKey, long settingsRevision, Duration heartbeatTimeout) {}
}
