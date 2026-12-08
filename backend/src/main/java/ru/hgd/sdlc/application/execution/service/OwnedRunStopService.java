package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.Objects;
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
    private final RunWorkerQueueRepository queue;

    @Transactional
    public RunEntity requestStop(UUID runId, User user, Consumer<RunEntity> validate) {
        var scheduleId = runs.findScheduleId(runId);
        scheduleId.ifPresent(schedules::findByIdForUpdate);
        var run = runs.findByIdForUpdate(runId).orElseThrow(() -> new NotFoundException("Run not found: " + runId));
        if (!Objects.equals(scheduleId.orElse(null), run.getScheduleId())) {
            throw new ConflictException("Run schedule changed concurrently");
        }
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

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean finishStop(RunWork work) {
        if (!queue.lockForTransition(work, RunStatus.STOPPING)) {
            return false;
        }
        var run = runs.findByIdForUpdate(work.runId()).orElseThrow();
        state.completeOwnedStop(run, work.workerId());
        return true;
    }
}
