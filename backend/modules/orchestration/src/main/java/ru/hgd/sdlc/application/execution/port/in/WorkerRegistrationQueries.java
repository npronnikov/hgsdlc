package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/** Read current worker registration and ready model-catalog targets. */
public interface WorkerRegistrationQueries {
    Optional<Entry> findByWorkerId(String workerId);

    List<Route> findReadyModelCatalogWorkers(String executionProfileKey, long settingsRevision, Duration timeout);
}
