package ru.hgd.sdlc.worker.application;

import static ru.hgd.sdlc.worker.domain.LabRunEntity.Status.*;

import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Decision;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Gate;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Kind;
import ru.hgd.sdlc.worker.domain.LabException;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.domain.LabRunEntity.Flow;
import ru.hgd.sdlc.worker.domain.LabRunEntity.Position;
import ru.hgd.sdlc.worker.domain.LabRunEntity.Effect;
import ru.hgd.sdlc.worker.domain.LabRunEntity.SessionMode;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Assignment;
import ru.hgd.sdlc.worker.application.port.out.GateRepositoryPort;
import ru.hgd.sdlc.worker.application.port.out.GateReviewRepositoryPort;
import ru.hgd.sdlc.worker.application.port.out.RunEventPort;
import ru.hgd.sdlc.worker.application.port.out.RunRepositoryPort;
import ru.hgd.sdlc.worker.application.port.out.WorkerRepositoryPort;

/**
 * An unchecked failure inside a public transactional method triggers rollback of its writes and trace events.
 * A connection failure during COMMIT can leave the outcome unknown. The saved Run state
 * lets command callers and worker ticks reconcile the result.
 * REST command failures propagate to LabErrorHandlerAdapter (domain errors) or Spring Boot (HTTP 500).
 * Tick failures go to RunTickService.settleFailure. Scheduled-call failures reach Spring's scheduled-task
 * error handler, which logs them and allows the next scheduled invocation.
 */
@Service
public class RunStateTxService {
    public record Attempt(UUID id, UUID sessionId, UUID tickId) {}

    private final RunRepositoryPort runs;
    private final RunEventPort events;
    private final WorkerRepositoryPort workers;
    private final GateRepositoryPort gates;
    private final GateReviewRepositoryPort reviews;
    private final WorkerRegistryService registry;

    public RunStateTxService(RunRepositoryPort runs, RunEventPort events, WorkerRepositoryPort workers, GateRepositoryPort gates, GateReviewRepositoryPort reviews,
                             WorkerRegistryService registry) {
        this.runs = runs;
        this.events = events;
        this.workers = workers;
        this.gates = gates;
        this.reviews = reviews;
        this.registry = registry;
    }

    /** Repeated cancellation of a stopping or terminal Run returns its current state. */
    @Transactional
    public LabRunEntity stop(UUID id, String actor) {
        LabRunEntity run = runs.lock(id);
        if (run.status() == WAITING_PROJECT) {
            runs.cancelWaiting(id);
            events.append(id, "PROJECT_WAIT_CANCELLED", actor);
        } else if (run.status().mayStop()) {
            runs.stopping(id);
            if (run.gateId() != null) {
                Gate gate = gates.lock(run.gateId());
                if (gate.status().equals("REVIEW")) reviews.cancel(gate.id());
                gates.close(gate.id(), "CANCELLED");
            }
            events.append(id, "STOPPING", actor);
        } else {
            return run;
        }
        return runs.get(id);
    }

    /** A recover command is explicit authorization to rerun an interrupted attempt. */
    @Transactional
    public LabRunEntity recover(UUID id, String actor) {
        LabRunEntity run = runs.lock(id);
        if (run.status() != CRASHED) throw LabException.conflict("Recovery is allowed only for crashed runs");
        runs.enqueueRetry(id);
        events.append(id, "CRASH_RETRY_AUTHORIZED", actor);
        return runs.get(id);
    }

    /** Failed preparation has no node attempt to retry. Lock the project before reactivating a failed Run. */
    @Transactional
    public LabRunEntity retry(UUID id, String actor) {
        UUID projectId = runs.get(id).projectId();
        boolean parallelAllowed = runs.lockProject(projectId);
        LabRunEntity run = runs.lock(id);
        if (run.status() != FAILED || run.attemptId() == null) {
            throw LabException.conflict("Retry requires a failed node attempt");
        }
        if (!parallelAllowed && runs.activeInProject(projectId)) {
            throw LabException.conflict("The project already has an active Run");
        }
        runs.enqueueRetry(id);
        events.append(id, "NODE_RETRY_AUTHORIZED", actor);
        return runs.get(id);
    }

    @Transactional
    public LabRunEntity retryPublish(UUID id, String actor) {
        LabRunEntity run = runs.lock(id);
        if (run.status() != PUBLISH_FAILED) throw LabException.conflict("Publication has not failed");
        runs.enqueuePublication(id);
        events.append(id, "PUBLICATION_RETRY_AUTHORIZED", actor);
        return runs.get(id);
    }

    /** A stale owner returns false. A write failure rolls back and reaches RunTickService.settleFailure. */
    @Transactional
    public boolean workspaceReady(LabRunEntity run, Assignment expected, Map<String, String> bases) {
        LabRunEntity current = guarded(run.id(), expected);
        if (current == null || current.status() != CREATED) return false;
        bases.forEach((alias, sha) -> runs.pinBase(run.id(), alias, sha));
        runs.markReady(run.id());
        events.append(run.id(), "WORKSPACE_READY", Long.toString(run.assignmentVersion()));
        return true;
    }

    /** A stale reservation returns false. Failed writes roll back and reach RunTickService.settleFailure. */
    @Transactional
    public boolean applyGate(LabRunEntity work, Assignment expected, Gate gate, String text, String digest) {
        LabRunEntity run = guarded(work.id(), expected);
        if (run == null || run.status() != QUEUED || !gate.id().equals(run.gateId())) return false;
        Gate current = gates.lock(gate.id());
        if (!current.status().equals("ACCEPTED")) return false;
        Position position = switch (current.decision()) {
            case ANSWER -> Position.AI1;
            case SUBMIT_INPUT, REWORK -> Position.AI2;
            case APPROVE -> Position.COMMAND;
        };
        if (current.decision() == Decision.SUBMIT_INPUT) {
            gates.recordArtifact(gate.id(), "requirements.md", digest);
        }
        gates.markApplied(gate.id());
        runs.applyContinuation(run.id(), current.decision() == Decision.SUBMIT_INPUT ? null : text, position);
        events.append(run.id(), "GATE_APPLIED", gate.id().toString());
        return true;
    }

    /** A stale state returns null and no prompt is sent. Database errors roll back and reach settleFailure. */
    @Transactional
    public Attempt begin(LabRunEntity work, Assignment expected, UUID tick, UUID session) {
        LabRunEntity run = guarded(work.id(), expected);
        if (run == null || run.gateId() != null || work.position() != run.position()) return null;
        boolean adjacent = run.status() == RUNNING && run.position() == Position.AI_FOLLOWUP && run.attemptId() == null;
        if (run.status() != QUEUED && !adjacent) return null;
        UUID attempt = run.attemptId();
        if (attempt == null) {
            attempt = UUID.randomUUID();
            runs.createAttempt(run, attempt, tick, session);
        } else {
            runs.resumeAttempt(attempt, tick);
        }
        UUID shared = run.sessionMode() == SessionMode.SHARED_RUN_SESSION && session != null ? session : run.sharedSession();
        runs.markRunning(run.id(), attempt, shared);
        events.append(run.id(), "DELIVERY_PERMITTED", attempt + " " + tick);
        return new Attempt(attempt, session, tick);
    }

    /** A stale permit returns false. Database errors roll back and reach RunTickService.settleFailure. */
    @Transactional
    public boolean advanceAdjacent(LabRunEntity work, Assignment expected, Attempt attempt) {
        LabRunEntity run = guarded(work.id(), expected);
        if (!currentPermit(run, attempt) || run.position() != Position.AI1 || run.flow() != Flow.FOLLOWUP) return false;
        runs.setAttemptState(attempt.id(), "COMPLETED");
        runs.advanceToAdjacentAi(run.id());
        events.append(run.id(), "ADJACENT_AI_PENDING", attempt.id().toString());
        return true;
    }

    /** A stale permit returns false. Failed writes roll back and reach RunTickService.settleFailure. */
    @Transactional
    public boolean finish(LabRunEntity work, Assignment expected, Attempt attempt, Kind gateKind, String prompt) {
        LabRunEntity run = guarded(work.id(), expected);
        if (!currentPermit(run, attempt)) return false;
        boolean clarification = gateKind == Kind.CLARIFICATION;
        runs.setAttemptState(attempt.id(), clarification ? "WAITING_GATE" : "COMPLETED");
        if (gateKind == null) {
            runs.markWaitingPublish(run.id());
            events.append(run.id(), "WAITING_PUBLISH", attempt.id().toString());
            return true;
        }
        UUID gate = UUID.randomUUID();
        gates.open(gate, run.id(), attempt.id(), gateKind, prompt);
        runs.markWaitingGate(run.id(), gate, clarification ? attempt.id() : null);
        events.append(run.id(), "GATE_OPENED", gate + " " + gateKind);
        return true;
    }

    /** A stale permit is ignored. Failure to persist FAILED rolls back and reaches the tick failure handler. */
    @Transactional
    public void failCommand(UUID id, Assignment expected, Attempt attempt, int exitCode) {
        LabRunEntity run = guarded(id, expected);
        if (!currentPermit(run, attempt)) return;
        runs.setAttemptState(attempt.id(), "FAILED");
        runs.setOutcome(id, FAILED, "Lab command exited with code " + exitCode);
        events.append(id, "FAILED", "Command exit " + exitCode);
    }

    private boolean currentPermit(LabRunEntity run, Attempt attempt) {
        return run != null && run.status() == RUNNING && attempt.id().equals(run.attemptId())
                && runs.hasPermit(attempt.id(), attempt.tickId());
    }

    /** A stale assignment returns null. Failed writes roll back and the tick records PUBLISH_FAILED when possible. */
    @Transactional
    public Effect authorizePublish(UUID id, Assignment expected, String alias, String wanted, String previous) {
        LabRunEntity run = guarded(id, expected);
        if (run == null || run.status() != WAITING_PUBLISH) return null;
        if (runs.authorizeEffect(id, alias, wanted, previous)) events.append(id, "PUBLISH_PERMITTED", alias);
        return runs.effect(id, alias);
    }

    /** Database failure rolls back confirmation. The publication tick reconciles remote refs before another push. */
    @Transactional
    public void confirmPublish(UUID id, Assignment expected, String alias) {
        LabRunEntity run = guarded(id, expected);
        if (run == null || run.status() != WAITING_PUBLISH) return;
        runs.confirmEffect(id, alias);
        events.append(id, "PUBLISH_CONFIRMED", alias);
        if (runs.allEffectsConfirmed(id)) {
            runs.complete(id);
            events.append(id, "COMPLETED", null);
        }
    }

    /** Failed reconciliation rolls back. RunTickService.settleFailure retries database failures while holding its slot. */
    @Transactional
    public void executionFailure(UUID id, Assignment expected, String error) {
        LabRunEntity run = guarded(id, expected);
        if (run == null) return;
        LabRunEntity.Status outcome = switch (run.status()) {
            case CREATED -> FAILED;
            case RUNNING -> CRASHED;
            case WAITING_PUBLISH -> PUBLISH_FAILED;
            default -> run.status();
        };
        if (run.status() == QUEUED || outcome != run.status()) {
            runs.setOutcome(id, outcome, error);
            if (outcome == CRASHED) runs.setAttemptState(run.attemptId(), "CRASHED");
            events.append(id, outcome == QUEUED ? "START_INCOMPLETE" : outcome.name(), error);
        }
    }

    /** Failed cancellation rolls back. Scheduled Stop processing can retry while the Run remains STOPPING. */
    @Transactional
    public void cancelAfterExit(UUID id, Assignment expected) {
        LabRunEntity run = guarded(id, expected);
        if (run != null && run.status() == STOPPING) {
            runs.setAttemptState(run.attemptId(), "CANCELLED");
            runs.cancel(id);
            events.append(id, "CANCELLED", null);
        }
    }

    /** Recovery failures roll back and propagate to startup recovery. The worker becomes ready only after recovery. */
    @Transactional
    public void recoverRunning(UUID id, Assignment expected) {
        LabRunEntity run = guarded(id, expected);
        if (run != null && run.status() == RUNNING) {
            runs.setAttemptState(run.attemptId(), "CRASHED");
            runs.setOutcome(id, CRASHED, "Previous worker exited during delivery");
            events.append(id, "CRASHED", "Previous worker incarnation exited");
        }
    }

    private LabRunEntity guarded(UUID id, Assignment expected) {
        if (!registry.self().id().equals(expected.workerId()) || !registry.self().incarnation().equals(expected.incarnation())
                || !workers.lockIncarnation(registry.self())) {
            return null;
        }
        LabRunEntity run = runs.lock(id);
        return runs.matches(run, expected) ? run : null;
    }

}
