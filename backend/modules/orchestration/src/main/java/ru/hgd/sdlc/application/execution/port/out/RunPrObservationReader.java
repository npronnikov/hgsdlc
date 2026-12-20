package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.RunPrStateView;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** An empty Optional requests the existing owner-specific read. An empty list is a valid observation. */
public interface RunPrObservationReader {
    Optional<List<RunPrStateView>> find(UUID runId);
}
