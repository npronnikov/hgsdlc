package ru.hgd.sdlc.application.serverstate.service;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Worker;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@RequiredArgsConstructor
public class ServerMetricQueryService {
    private static final Duration MAX_QUERY_RANGE = Duration.ofDays(7);
    public static final int MAX_SAMPLES = 5000;

    private final ServerMetricSampleRepository repository;
    private final SettingsRepository settings;

    public ServerMetricHistory findSamples(String workerId, Instant from, Instant to) {
        if (from == null || to == null) {
            throw new ValidationException("from and to are required");
        }
        if (!from.isBefore(to)) {
            throw new ValidationException("from must be before to");
        }
        if (Duration.between(from, to).compareTo(MAX_QUERY_RANGE) > 0) {
            throw new ValidationException("time range must not exceed 7 days");
        }
        return repository.findHistory(workerId, from, to, MAX_SAMPLES);
    }

    public Optional<Long> findExecutionSettingsRevision() {
        return settings.findById(WorkerExecutionSettings.REVISION_KEY)
                .map(WorkerExecutionSettings::requireValidRevision);
    }

    public boolean workerScoped() {
        return repository.workerScoped();
    }

    public List<Worker> findWorkers() {
        return repository.findWorkers();
    }
}
