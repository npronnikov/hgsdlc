package ru.hgd.sdlc.worker.application;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.worker.application.port.in.RunQueuePort;
import ru.hgd.sdlc.worker.domain.LabException;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.application.port.out.ExecutionCheckpointPort;
import ru.hgd.sdlc.worker.application.port.out.RunRepositoryPort;
import ru.hgd.sdlc.worker.application.port.out.RunRepositoryPort.QueueEntry;

/**
 * Unhandled scan/heartbeat failures reach Spring's scheduled-task error handler, which logs the error.
 * Subsequent timer invocations run again. Persisted work remains available for the next scan.
 */
@Service
public class RunQueueService implements RunQueuePort {
    private final RunRepositoryPort runs;
    private final WorkerRegistryService registry;
    private final RunCommandService commands;
    private final ExecutionCheckpointPort barriers;
    private final RunPlacementTxService placement;

    public RunQueueService(RunRepositoryPort runs, WorkerRegistryService registry, RunCommandService commands,
                             ExecutionCheckpointPort barriers, RunPlacementTxService placement) {
        this.runs = runs;
        this.registry = registry;
        this.commands = commands;
        this.barriers = barriers;
        this.placement = placement;
    }

    @Override
    public void heartbeat() throws InterruptedException {
        if (!registry.isReady()) return;
        barriers.hit(ExecutionCheckpointPort.Point.BEFORE_HEARTBEAT, null);
        registry.heartbeat();
    }

    @Override
    public void scan() {
        if (!registry.isReady()) return;
        stopScan();
        for (UUID id : registry.abandoned()) {
            if (registry.transferCreated(id)) commands.wakeFromScheduler(id);
        }
        QueueEntry after = null;
        List<QueueEntry> page;
        do {
            page = runs.queue(registry.self().id(), after);
            for (QueueEntry queued : page) receive(queued.id());
            if (!page.isEmpty()) after = page.getLast();
        } while (page.size() == 64);
    }

    @Override
    public void stopScan() {
        if (!registry.isReady()) return;
        runs.ids(registry.self().id(), LabRunEntity.Status.STOPPING).forEach(this::receive);
    }

    @Override
    public void admitProjectWaiters() {
        if (!registry.isReady()) return;
        for (UUID project : runs.projectsWithReadyWaiters()) {
            placement.admitWaitingProject(project).ifPresent(commands::wakeFromScheduler);
        }
    }

    private void receive(UUID id) {
        var assignment = registry.binding(id).assignment();
        try {
            commands.receiveWake(id, assignment);
        } catch (LabException changed) {
            if (changed.status() != 409) throw changed;
        }
    }
}
