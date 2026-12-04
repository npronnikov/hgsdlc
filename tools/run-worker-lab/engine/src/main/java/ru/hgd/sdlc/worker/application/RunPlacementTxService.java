package ru.hgd.sdlc.worker.application;

import static ru.hgd.sdlc.worker.domain.LabRunEntity.Status.CREATED;
import static ru.hgd.sdlc.worker.domain.LabRunEntity.Status.WAITING_PROJECT;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.worker.application.command.CreateRunCommand;
import ru.hgd.sdlc.worker.application.port.out.RequestReceiptStorePort;
import ru.hgd.sdlc.worker.application.port.out.RunPlacementRepositoryPort;
import ru.hgd.sdlc.worker.application.port.out.RunPlacementRepositoryPort.CreateRequest;
import ru.hgd.sdlc.worker.application.port.out.RunPlacementRepositoryPort.WorkerSelection;
import ru.hgd.sdlc.worker.application.port.out.WorkerPoolRepositoryPort;
import ru.hgd.sdlc.worker.application.result.RunActionResult;
import ru.hgd.sdlc.worker.domain.LabException;
import ru.hgd.sdlc.worker.domain.WorkerPool;

@Service
public class RunPlacementTxService {
    private final RunPlacementRepositoryPort runs;
    private final WorkerPoolRepositoryPort workers;
    private final RequestReceiptStorePort receipts;
    private final WorkerRegistryService registry;
    private final long staleMs;

    public RunPlacementTxService(RunPlacementRepositoryPort runs, WorkerPoolRepositoryPort workers, RequestReceiptStorePort receipts,
                                 WorkerRegistryService registry, @Value("${lab.stale-ms}") long staleMs) {
        this.runs = runs;
        this.workers = workers;
        this.receipts = receipts;
        this.registry = registry;
        this.staleMs = staleMs;
    }

    /** A key conflict or unavailable worker rolls back the Run, its repositories, events and receipt. */
    @Transactional
    public RunActionResult createRun(CreateRunCommand command, String actor, UUID key, Instant receivedAt, Instant validatedAt) {
        return receipts.once(actor, key, "create", command, RunActionResult.class,
                () -> placeNewRun(new CreateRequest(command, actor, receivedAt, validatedAt)));
    }

    private RunActionResult placeNewRun(CreateRequest request) {
        UUID id = UUID.randomUUID();
        Optional<WorkerSelection> placement = initialPlacement(request.command().projectId());
        String owner = placement.map(WorkerSelection::owner).orElse(null);
        String workerId = registry.workerId();
        UUID incarnation = registry.incarnation();

        runs.saveNewRun(id, request, owner, workerId, incarnation);
        if (placement.isEmpty()) {
            runs.event(id, workerId, incarnation, "WAITING_PROJECT", request.actor());
            return new RunActionResult(id, WAITING_PROJECT);
        }

        runs.recordWorkerSelection(id, placement.get(), false, workerId, incarnation);
        runs.event(id, workerId, incarnation, "CREATED", request.actor());
        return new RunActionResult(id, CREATED);
    }

    /** An empty placement means the Run must wait for its project. */
    private Optional<WorkerSelection> initialPlacement(UUID project) {
        if (mustWaitForProject(project)) return Optional.empty();
        WorkerSelection placement = selectWorker().orElseThrow(() -> LabException.unavailable("No ready workers"));
        return Optional.of(placement);
    }

    private boolean mustWaitForProject(UUID project) {
        boolean parallelAllowed = runs.lockProject(project);
        return !parallelAllowed && (runs.activeInProject(project) || runs.firstProjectWaiter(project).isPresent());
    }

    /** Failed admission rolls back. The scheduler logs unhandled errors and tries again on its next scan. */
    @Transactional
    public Optional<UUID> admitWaitingProject(UUID project) {
        boolean parallelAllowed = runs.lockProject(project);
        if (!parallelAllowed && runs.activeInProject(project)) return Optional.empty();
        Optional<UUID> next = runs.firstProjectWaiter(project);
        if (next.isEmpty()) return Optional.empty();
        Optional<WorkerSelection> selected = selectWorker();
        if (selected.isEmpty()) return Optional.empty();

        UUID id = next.get();
        WorkerSelection placement = selected.get();
        if (!runs.admitWaiting(id, placement.owner())) return Optional.empty();
        String workerId = registry.workerId();
        UUID incarnation = registry.incarnation();
        runs.recordWorkerSelection(id, placement, true, workerId, incarnation);
        runs.event(id, workerId, incarnation, "PROJECT_ADMITTED", placement.owner());
        return next;
    }

    private Optional<WorkerSelection> selectWorker() {
        workers.lockAll();
        WorkerPool pool = workers.assignmentPool(staleMs, "");
        return pool.shortestQueue().map(owner -> new WorkerSelection(owner, pool, staleMs, Instant.now()));
    }
}
