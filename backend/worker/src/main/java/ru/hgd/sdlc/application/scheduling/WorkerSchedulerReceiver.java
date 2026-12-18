package ru.hgd.sdlc.application.scheduling;

import ru.hgd.sdlc.application.execution.port.in.WorkerRegistrationQueries;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Exact-recipient validation for both private HTTP and standalone Java delivery. */
public final class WorkerSchedulerReceiver {
    private final WorkerRegistrationSession session;
    private final WorkerRegistrationQueries registry;
    private final RunActivityRegistry activities;
    private final OwnedRunDispatcher dispatcher;
    private final SchedulerInvocationJournal journal;
    private final SchedulerInvocationExecutor executor;

    public WorkerSchedulerReceiver(WorkerRegistrationSession session, WorkerRegistrationQueries registry,
            RunActivityRegistry activities, OwnedRunDispatcher dispatcher, SchedulerInvocationJournal journal,
            SchedulerInvocationExecutor executor) {
        this.session = session;
        this.registry = registry;
        this.activities = activities;
        this.dispatcher = dispatcher;
        this.journal = journal;
        this.executor = executor;
    }

    public Optional<UUID> readyIncarnation(String workerId) {
        if (!session.identity().workerId().equals(workerId)) return Optional.empty();
        var target = SchedulerTarget.worker(workerId, session.identity().incarnationId());
        return ready(target) ? Optional.of(target.incarnationId()) : Optional.empty();
    }

    public Response execute(UUID invocationId, SchedulerTarget target) {
        return receive(invocationId, target, true);
    }

    public Response status(UUID invocationId, SchedulerTarget target) {
        return receive(invocationId, target, false);
    }

    private Response receive(UUID invocationId, SchedulerTarget target, boolean accept) {
        if (!current(target)) return new Response(409, null);
        var execution = journal.find(invocationId).orElse(null);
        if (execution == null) return new Response(404, null);
        if (execution.task().job().scope() != SchedulerJobName.Scope.WORKER || !execution.target().equals(target)) {
            return new Response(409, null);
        }
        if (execution.state().terminal()) return response(execution);
        if (accept) {
            if (!ready(target)) return new Response(503, null);
            try {
                execution = executor.accept(invocationId, target);
            } catch (IllegalArgumentException stale) {
                return new Response(409, null);
            }
        }
        return response(execution);
    }

    private Response response(SchedulerExecution execution) {
        int status = execution.state().terminal() ? 200
                : execution.state() == SchedulerExecutionState.RUNNING ? 202 : 429;
        return new Response(status, new Receipt(execution.state(), execution.result()));
    }

    public Response wake(UUID invocationId, UUID runId, SchedulerTarget target) {
        if (!current(target)) return new Response(409, null);
        if (!ready(target)) return new Response(503, null);
        var execution = journal.find(invocationId).orElse(null);
        if (execution == null) return new Response(404, null);
        if (execution.task().job() != SchedulerJobName.RUN_SCHEDULE_DISPATCH
                || !journal.hasPendingWake(invocationId, runId, target)) return new Response(409, null);
        var identity = new Identity(target.workerId(), target.incarnationId());
        // Owner and the Run's durable dispatch/command state are checked inside the dispatcher.
        return new Response(dispatcher.wake(identity, runId) ? 202 : 409, null);
    }

    private boolean ready(SchedulerTarget target) {
        return session.acceptsWork() && activities.admitsNewWork() && registration(target)
                .filter(row -> row.state() == State.READY).isPresent();
    }

    private boolean current(SchedulerTarget target) {
        return registration(target).isPresent();
    }

    private Optional<Entry> registration(SchedulerTarget target) {
        if (target == null || target.kind() != SchedulerJobName.Scope.WORKER || !target.bound()
                || !session.identity().workerId().equals(target.workerId())
                || !Objects.equals(session.identity().incarnationId(), target.incarnationId())) return Optional.empty();
        return registry.findByWorkerId(target.workerId())
                .filter(row -> row.registration().identity().equals(session.identity()));
    }

    public record Receipt(SchedulerExecutionState state, SchedulerJobResult result) {}

    public record Response(int httpStatus, Receipt receipt) {
        public SchedulerDeliveryAttempt.Result delivery() {
            return SchedulerHttpStatus.delivery(httpStatus);
        }
    }
}
