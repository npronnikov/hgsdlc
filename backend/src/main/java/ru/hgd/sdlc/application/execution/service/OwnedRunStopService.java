package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.RunStatusChangeLock;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStopReason;

import java.util.UUID;
import java.util.function.Consumer;

/** Durable Stop for the owned runtime, enabled with the rest of worker execution v2. */
@RequiredArgsConstructor
public class OwnedRunStopService {
    private final ExecutionRunRepository runs;
    private final ExecutionRunScheduleRepository schedules;
    private final AuthorizationService authorization;
    private final IdentityPort identities;
    private final RunStateTxService state;
    private final RunWakeUseCase workers;
    private final OwnedGateInputApplier gateInputs;
    private final OwnedGateInputTransitions gateInputTransitions;
    private final WorkerRegistryRepository registry;
    private final RunWorkerQueueRepository queue;

    @Transactional
    public RunEntity requestStop(UUID runId, User user, Consumer<RunEntity> validate) {
        var run = RunStatusChangeLock.lock(runs, schedules, runId);
        if (user != null) {
            authorization.requireRunOperate(runId, user);
        }
        switch (run.getStatus()) {
            case STOPPING, COMPLETED, FAILED, CANCELLED -> {
                return run;
            }
            default -> { }
        }
        validate.accept(run);
        state.recordStopRequested(run, user == null ? ActorType.SYSTEM : ActorType.HUMAN,
                identities.resolveActorId(user));
        workers.wakeAfterCommit(runId);
        return run;
    }

    public boolean finishStop(RunWork work) {
        return gateInputTransitions.finishStop(work, gateInputs.observeForStop(work));
    }

    @Transactional
    public void requestOperatorStop(Identity owner, UUID runId, String actorId) {
        if (!registry.lockOperatorShutdown(owner)) {
            return;
        }
        var run = RunStatusChangeLock.lock(runs, schedules, runId);
        if (queue.findOwner(runId).filter(owner.workerId()::equals).isEmpty() || !run.getStatus().isActive()
                || run.getStatus().isStoppingOrCancelled()) {
            return;
        }
        state.recordStopRequested(run, ActorType.HUMAN, actorId, RunStopReason.WORKER_OPERATOR_SHUTDOWN);
    }
}
