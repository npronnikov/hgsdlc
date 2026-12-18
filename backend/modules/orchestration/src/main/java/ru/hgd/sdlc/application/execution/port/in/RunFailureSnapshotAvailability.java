package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.util.List;

public interface RunFailureSnapshotAvailability {
    Boolean failureSnapshotAvailabilityForResponse(RunEntity run, List<RunRepositoryEntity> repositories,
                                                    String authorization, boolean includeLiveAvailability);
}
