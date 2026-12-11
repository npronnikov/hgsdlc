package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.RunFailureSnapshotAvailability;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerFailureSnapshot;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.List;

public class RoutedRunFailureSnapshotAvailability implements RunFailureSnapshotAvailability {
    private final RunOwnerFailureSnapshot owner;

    public RoutedRunFailureSnapshotAvailability(RunOwnerFailureSnapshot owner) {
        this.owner = owner;
    }

    @Override
    public Boolean failureSnapshotAvailabilityForResponse(RunEntity run, List<RunRepositoryEntity> repositories,
                                                          String authorization, boolean includeLiveAvailability) {
        boolean eligible = run != null && run.getStatus() == RunStatus.FAILED && run.getClearedAt() == null
                && run.getPublishMode() != null && run.getPublishMode() != RunPublishMode.LOCAL
                && repositories != null && repositories.stream().anyMatch(repository ->
                        repository.getRepoUrl() != null && !repository.getRepoUrl().isBlank());
        if (!eligible) {
            return false;
        }
        if (!includeLiveAvailability) {
            return null;
        }
        try {
            return owner.isAvailable(run.getId(), authorization);
        } catch (RunWorkerUnavailableException unavailable) {
            return null;
        }
    }
}
