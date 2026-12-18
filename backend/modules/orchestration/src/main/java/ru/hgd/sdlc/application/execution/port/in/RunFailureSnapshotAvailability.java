package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RepositoryView;

import java.util.List;

public interface RunFailureSnapshotAvailability {
    Boolean failureSnapshotAvailabilityForResponse(RunView run, List<RepositoryView> repositories,
                                                    String authorization, boolean includeLiveAvailability);
}
