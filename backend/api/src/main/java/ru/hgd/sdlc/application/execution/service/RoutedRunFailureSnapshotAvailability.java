package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.RunFailureSnapshotAvailability;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerFailureSnapshot;
import ru.hgd.sdlc.application.execution.support.FailureSnapshotStates;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.util.List;

public class RoutedRunFailureSnapshotAvailability implements RunFailureSnapshotAvailability {
    private final RunOwnerFailureSnapshot owner;

    public RoutedRunFailureSnapshotAvailability(RunOwnerFailureSnapshot owner) {
        this.owner = owner;
    }

    @Override
    public Boolean failureSnapshotAvailabilityForResponse(RunEntity run, List<RunRepositoryEntity> repositories,
                                                          String authorization, boolean includeLiveAvailability) {
        if (!FailureSnapshotStates.eligible(run, repositories)) {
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
