package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.RunFailureSnapshotAvailability;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerFailureSnapshot;
import ru.hgd.sdlc.application.execution.support.FailureSnapshotStates;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RepositoryView;

import java.util.List;

public class RoutedRunFailureSnapshotAvailability implements RunFailureSnapshotAvailability {
    private final RunOwnerFailureSnapshot owner;

    public RoutedRunFailureSnapshotAvailability(RunOwnerFailureSnapshot owner) {
        this.owner = owner;
    }

    @Override
    public Boolean failureSnapshotAvailabilityForResponse(RunView run, List<RepositoryView> repositories,
                                                          String authorization, boolean includeLiveAvailability) {
        if (!FailureSnapshotStates.eligible(run, repositories)) {
            return false;
        }
        if (!includeLiveAvailability) {
            return null;
        }
        try {
            return owner.isAvailable(run.id(), authorization);
        } catch (RunWorkerUnavailableException unavailable) {
            return null;
        }
    }
}
