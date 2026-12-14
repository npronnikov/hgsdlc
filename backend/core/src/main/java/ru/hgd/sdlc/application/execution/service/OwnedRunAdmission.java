package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.RunUserFilePreparation.PreparedUserFile;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceRoot;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Installed by the owned runtime once its registry and shared settings are available. */
@RequiredArgsConstructor
public class OwnedRunAdmission {
    private final WorkerPlacementService placement;
    private final WorkerRegistryRepository registry;
    private final OwnedRunCreationRepository repository;
    private final PlacementRequirements requirements;

    public Requirements preflight() {
        return requirements.current();
    }

    /** Acquire the owner locks after the project lock, then insert the Run and attachments in that transaction. */
    public Supplier<Consumer<RunEntity>> prepareInsert(Requirements preflight,
            List<PreparedUserFile> files) {
        var preparedFiles = List.copyOf(files);
        return () -> {
            var candidates = placement.lockCandidates(preflight.profileKey(), preflight.settingsRevision(),
                    preflight.heartbeatTimeout());
            return run -> insert(run, preflight, candidates, preparedFiles);
        };
    }

    public Supplier<Consumer<RunEntity>> prepareBenchmarkInsert(Requirements preflight,
            WorkerRegistryRepository.Identity owner) {
        return () -> {
            if (!registry.lockReadyIncarnations(Set.of(owner))) {
                throw new RunWorkerUnavailableException("The benchmark source worker is unavailable");
            }
            var entry = registry.findByWorkerId(owner.workerId()).orElseThrow();
            var registration = entry.registration();
            if (!registration.executionProfileKey().equals(preflight.profileKey())
                    || entry.settingsAppliedRevision() != preflight.settingsRevision()) {
                throw new RunWorkerUnavailableException("The benchmark source worker has not applied the launch settings");
            }
            return run -> {
                requireCurrentSettings(preflight);
                insertOnOwner(run, registration, List.of());
            };
        };
    }

    private void insert(RunEntity run, Requirements preflight, List<WorkerRegistryRepository.Identity> candidates,
            List<PreparedUserFile> files) {
        requireCurrentSettings(preflight);
        var owner = placement.selectLocked(candidates)
                .orElseThrow(() -> new RunWorkerUnavailableException("No compatible ready worker"));
        var registration = registry.findByWorkerId(owner.workerId()).orElseThrow().registration();
        insertOnOwner(run, registration, files);
    }

    private void requireCurrentSettings(Requirements preflight) {
        if (!preflight.equals(requirements.current())) {
            throw new RunWorkerUnavailableException("Worker settings changed during launch preparation");
        }
    }

    private void insertOnOwner(RunEntity run, WorkerRegistryRepository.Registration registration,
            List<PreparedUserFile> files) {
        run.setWorkspaceRoot(RunWorkspaceRoot.resolve(registration.workspaceRoot(), run.getId()).toString());
        repository.insertRun(run, registration.identity().workerId());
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
