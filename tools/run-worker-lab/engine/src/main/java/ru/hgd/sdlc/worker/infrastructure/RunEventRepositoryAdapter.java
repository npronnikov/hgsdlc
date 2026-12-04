package ru.hgd.sdlc.worker.infrastructure;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.worker.application.WorkerRegistryService;
import ru.hgd.sdlc.worker.application.port.out.RunEventPort;
import ru.hgd.sdlc.worker.application.port.out.RunRepositoryPort;

@Component
public class RunEventRepositoryAdapter implements RunEventPort {
    private static final Logger log = LoggerFactory.getLogger(RunEventRepositoryAdapter.class);
    private final RunRepositoryPort runs;
    private final WorkerRegistryService registry;

    public RunEventRepositoryAdapter(RunRepositoryPort runs, WorkerRegistryService registry) {
        this.runs = runs;
        this.registry = registry;
    }

    @Override
    public void append(UUID run, String event, String detail) {
        runs.event(run, registry.workerId(), registry.incarnation(), event, detail);
    }

    @Override
    public void record(UUID run, String event, String detail) {
        try {
            append(run, event, detail);
        } catch (DataAccessException failure) {
            log.debug("Could not record {} for Run {}", event, run, failure);
        }
    }
}
