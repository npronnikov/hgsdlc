package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.port.in.WorkerRunProcessState;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public class WorkerRunProcessStateService implements WorkerRunProcessState {
    private final ExecutionRunRepository runs;

    public WorkerRunProcessStateService(ExecutionRunRepository runs) {
        this.runs = runs;
    }

    @Override
    public Optional<RunState> find(UUID runId) {
        return runs.findById(runId).map(run -> new RunState(run.getStatus(), run.getLaunchSource(), run.getClearedAt() != null));
    }

    @Override
    public void recordUnmanaged(UUID runId, AcpProcessStatus status, Long pid, Instant startedAt, Instant lastSeenAt,
                                String command) {
        runs.findById(runId).ifPresent(run -> {
            run.setAcpProcessStatus(status);
            run.setAcpProcessStartedAt(startedAt);
            run.setAcpProcessLastSeenAt(lastSeenAt);
            run.setAcpProcessCommand(command);
            run.setAcpProcessPid(pid);
            runs.save(run);
        });
    }

    @Override
    public void clearUnmanaged(UUID runId, AcpProcessStatus status, Instant lastSeenAt) {
        runs.findById(runId).ifPresent(run -> {
            run.setAcpProcessStatus(status);
            run.setAcpProcessLastSeenAt(lastSeenAt);
            run.setAcpProcessPid(null);
            runs.save(run);
        });
    }
}
