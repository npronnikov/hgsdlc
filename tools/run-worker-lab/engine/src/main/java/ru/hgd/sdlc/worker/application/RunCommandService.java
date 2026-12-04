package ru.hgd.sdlc.worker.application;

import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.worker.application.port.out.RunEventPort;
import ru.hgd.sdlc.worker.application.port.out.WorkerRoutingPort;
import ru.hgd.sdlc.worker.application.result.RunActionResult;
import ru.hgd.sdlc.worker.application.result.GateReviewDecisionResult;
import ru.hgd.sdlc.worker.application.command.CreateRunCommand;
import ru.hgd.sdlc.worker.application.port.in.ExecutionCommandPort;
import ru.hgd.sdlc.worker.domain.GateReview;
import ru.hgd.sdlc.worker.domain.GateReview.Verdict;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Submission;
import ru.hgd.sdlc.worker.domain.LabException;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Assignment;
import ru.hgd.sdlc.worker.application.port.out.ExecutionCheckpointPort;
import ru.hgd.sdlc.worker.application.port.out.GateRepositoryPort.Message;
import ru.hgd.sdlc.worker.application.port.out.RunRepositoryPort;

/**
 * Command entry points propagate synchronous failures to the REST adapter and LabErrorHandlerAdapter.
 * Errors inside a transactional call trigger rollback and use Spring Boot's HTTP 500 path for database errors.
 * A lost COMMIT response can leave a durable receipt. Retry the same key to resolve that outcome.
 * Wake delivery runs separately, after the command's transaction has committed.
 */
@Service
public class RunCommandService implements ExecutionCommandPort {
    private static final Logger log = LoggerFactory.getLogger(RunCommandService.class);
    private final WorkerRegistryService registry;
    private final WorkerRoutingPort routing;
    private final RunStateTxService tx;
    private final RunPlacementTxService placement;
    private final CreateRunValidator createRunValidator;
    private final GateDecisionService gates;
    private final LocalRunAdmission admission;
    private final RunTickService ticks;
    private final ExecutionCheckpointPort barriers;
    private final RunEventPort trace;
    private final RunRepositoryPort runs;
    private final ThreadPoolExecutor deliveries = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), Thread.ofPlatform().name("lab-wake-", 0).factory(),
            new ThreadPoolExecutor.DiscardPolicy());

    public RunCommandService(WorkerRegistryService registry, WorkerRoutingPort routing,
                             RunStateTxService tx, RunPlacementTxService placement, CreateRunValidator createRunValidator,
                             GateDecisionService gates, LocalRunAdmission admission, RunTickService ticks,
                             ExecutionCheckpointPort barriers, RunRepositoryPort runs, RunEventPort trace) {
        this.registry = registry;
        this.routing = routing;
        this.tx = tx;
        this.placement = placement;
        this.createRunValidator = createRunValidator;
        this.gates = gates;
        this.admission = admission;
        this.ticks = ticks;
        this.barriers = barriers;
        this.trace = trace;
        this.runs = runs;
    }

    /** Validation errors propagate as HTTP 400. A creation/key/capacity failure leaves the transaction uncommitted. */
    @Override
    public RunActionResult createRun(CreateRunCommand command, String actor, UUID key) {
        Instant receivedAt = Instant.now();
        createRunValidator.validate(command);
        Instant validatedAt = Instant.now();
        return placement.createRun(command, actor, key, receivedAt, validatedAt);
    }

    /** Delivery failures are logged in wake(). The owner's periodic scan picks up the committed Run. */
    @Override
    public void dispatchStartRun(UUID runId) {
        wake(runId);
    }

    /** A missing Run propagates as HTTP 404. Failure in tx.stop rolls back the stop request. */
    @Override
    public LabRunEntity stop(UUID id, String actor) {
        LabRunEntity result = tx.stop(id, actor);
        if (result.workerId() != null) wake(id);
        return result;
    }

    /** Gate validation failures propagate as HTTP 400/404/409 after rollback. Wake delivery follows the commit. */
    @Override
    public RunActionResult decide(UUID gateId, String actor, UUID key, Submission submission) {
        RunActionResult result = gates.decide(gateId, actor, key, submission);
        wake(result.runId());
        return result;
    }

    /** Text, Gate and key errors propagate as HTTP 400/404/409. No partial comment is committed. */
    @Override
    public Message comment(UUID gateId, String actor, UUID key, String text) {
        return gates.comment(gateId, actor, key, text);
    }

    /** Stale Gate/key errors propagate as HTTP 409. Missing Gate returns 404. The review transaction rolls back. */
    @Override
    public GateReview startReview(UUID gateId, String actor, UUID key, GateReview.Start start) {
        return gates.startReview(gateId, actor, key, start);
    }

    /** Invalid/stale votes propagate as HTTP 400/404/409. The vote and any final Gate transition roll back together. */
    @Override
    public GateReviewDecisionResult vote(UUID gateId, String actor, UUID key, Verdict verdict) {
        var result = gates.vote(gateId, actor, key, verdict);
        if (result.accepted() != null) wake(result.accepted().runId());
        return result;
    }

    /** Stale or unsupported states roll back as HTTP 409, before a wake is attempted. */
    @Override
    public LabRunEntity recover(UUID runId, String actor) {
        LabRunEntity result = tx.recover(runId, actor);
        wake(runId);
        return result;
    }

    @Override
    public LabRunEntity retry(UUID runId, String actor) {
        LabRunEntity result = tx.retry(runId, actor);
        wake(runId);
        return result;
    }

    @Override
    public LabRunEntity retryPublish(UUID runId, String actor) {
        LabRunEntity result = tx.retryPublish(runId, actor);
        wake(runId);
        return result;
    }

    /** Missing Run propagates as HTTP 404. Asynchronous delivery errors are handled by wake(). */
    @Override
    public void requestWake(UUID id) {
        if (runs.get(id).workerId() != null) wake(id);
    }

    private void wake(UUID id) {
        wake(id, "WAKE_ROUTED");
    }

    void wakeFromScheduler(UUID id) {
        wake(id, "SCHEDULER_WAKE_ROUTED");
    }

    /**
     * Runtime delivery errors are logged at DEBUG and the persisted queue remains eligible for another scan.
     * Interruption ends this delivery. The bounded executor may discard a signal when full or shutting down.
     */
    private void wake(UUID id, String traceEvent) {
        deliveries.execute(() -> {
            try {
                barriers.hit(ExecutionCheckpointPort.Point.BEFORE_WAKE_DELIVERY, id);
                var owner = registry.binding(id);
                if (registry.isReady() && owner.assignment().workerId().equals(registry.self().id())) {
                    receiveWake(id, owner.assignment());
                } else {
                    if (owner.available()) trace.record(id, traceEvent, owner.assignment().workerId());
                    routing.wake(id, owner);
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException lostWake) {
                log.debug("Wake for {} was not delivered", id, lostWake);
            }
        });
    }

    /**
     * Stale assignment is rejected synchronously as HTTP 409. Once admitted, failures run through
     * RunTickService.tick and settleFailure on the worker thread.
     */
    @Override
    public void receiveWake(UUID id, Assignment expected) {
        if (!registry.local(id, expected)) throw LabException.conflict("Stale worker assignment");
        LabRunEntity run = runs.get(id);
        if (!runs.matches(run, expected)) throw LabException.conflict("Stale worker assignment");
        switch (run.status()) {
            case STOPPING -> {
                if (!admission.signal(id)) tx.cancelAfterExit(id, expected);
            }
            case CREATED, QUEUED, WAITING_PUBLISH -> admission.submit(id, slot -> ticks.tick(id, expected, slot), () -> wake(id));
            default -> { }
        }
    }

    @PreDestroy
    public void close() { deliveries.shutdownNow(); }
}
