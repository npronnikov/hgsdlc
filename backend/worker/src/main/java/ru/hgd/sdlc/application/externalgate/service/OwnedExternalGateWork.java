package ru.hgd.sdlc.application.externalgate.service;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpRequest;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpResponse;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.PollPending;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.TerminalResult;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.OwnedExternalGateCallbackRepository;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateExchangeJournal.AppendExchangeRequest;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerFence;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Short owner/Run/Gate transactions. Provider calls are made only after these transactions return. */
@Service
@RequiredArgsConstructor
@Conditional(WorkerExecutionMode.V2Schema.class)
public class OwnedExternalGateWork {
    enum Action { APPLY_RESULT, TRIGGER, RECOVER_DISPATCH, POLL, TIMEOUT }
    enum Delivery { ACCEPTED, DEFINITELY_UNSENT, UNKNOWN, REJECTED }

    record Candidate(RunEntity run, ExternalGateExecutionEntity gate, Action action) {}
    record TriggerClaim(UUID gateId, UUID exchangeId, int dispatchAttempt) {}
    record TriggerObservation(Delivery delivery, ExternalGateHttpResponse response, String locator,
            String code, String message, long durationMs) {}

    private final RunWorkerQueueRepository queue;
    private final ExecutionRunRepository runs;
    private final ExecutionNodeExecutionRepository attempts;
    private final ExternalGateExecutionRepository gates;
    private final OwnedExternalGateCallbackRepository inbox;
    private final ExternalGateExchangeJournal journal;
    private final OwnedExternalGateCallbackResolver resolver;
    private final ExternalGateProperties properties;
    private final AuditTxService audit;
    private final JsonPayloads json;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    Optional<Candidate> findDue(RunWork work) {
        return Optional.ofNullable(lockCurrent(work)).filter(candidate -> candidate.action() != null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    boolean isDue(RunWork work, Candidate expected) {
        return sameCandidate(lockCurrent(work), expected);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    Optional<TriggerClaim> claimTrigger(RunWork work, Candidate expected, ExternalGateHttpRequest request) {
        var current = lockCurrent(work);
        if (!sameCandidate(current, expected) || current.action() != Action.TRIGGER) return Optional.empty();
        var gate = current.gate();
        var exchange = journal.appendExchange(exchange(gate, "TRIGGER", request, null, "PENDING", null));
        gate.setStatus(ExternalGateExecutionStatus.DISPATCHING);
        gate.setDispatchAttempts(gate.getDispatchAttempts() + 1);
        gate.setNextDispatchAt(null);
        gates.save(gate);
        return Optional.of(new TriggerClaim(gate.getId(), exchange.getId(), gate.getDispatchAttempts()));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    boolean canDeliver(RunWork work, TriggerClaim claim) {
        var current = lockCurrent(work);
        return sameTrigger(current, claim) && current.action() == Action.RECOVER_DISPATCH;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void recoverDispatch(RunWork work, Candidate expected) {
        var current = lockCurrent(work);
        if (!sameCandidate(current, expected) || current.action() != Action.RECOVER_DISPATCH) return;
        String reason = "The owner did not record the trigger outcome";
        var gate = current.gate();
        journal.recordAbandonedOwnedTrigger(gate.getId(), reason);
        markDeliveryUnknown(work, gate, reason);
        gates.save(gate);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void finishTrigger(RunWork work, TriggerClaim claim, TriggerObservation observed) {
        var current = lockCurrent(work);
        if (!sameTrigger(current, claim)) return;
        var gate = current.gate();
        var delivery = observed.delivery();
        String observation = switch (delivery) {
            case ACCEPTED -> "ACCEPTED";
            case UNKNOWN -> "DELIVERY_UNKNOWN";
            case DEFINITELY_UNSENT, REJECTED -> "ERROR";
        };
        journal.recordOwnedTriggerResponse(gate.getId(), claim.exchangeId(), observed.response(),
                observation, observed.code(), observed.message(), observed.durationMs());
        // A callback that arrived during the POST is authoritative even when that POST had an uncertain response.
        if (current.action() == Action.APPLY_RESULT) return;
        if (current.action() == Action.TIMEOUT) {
            resolver.finishTimeout(work, current.run(), gate);
            return;
        }
        var now = inbox.databaseNow();
        switch (delivery) {
            case ACCEPTED -> {
                gate.setStatus(ExternalGateExecutionStatus.WAITING);
                gate.setExternalPhase("QUEUE");
                gate.setExternalLocator(observed.locator());
                gate.setErrorCode(null);
                if (gate.getCompletionMode() == ExternalGateCompletionMode.POLLING) {
                    gate.setNextPollAt(now);
                }
            }
            case DEFINITELY_UNSENT -> {
                gate.setStatus(ExternalGateExecutionStatus.DISPATCH_PENDING);
                gate.setNextDispatchAt(now.plus(properties.getDispatchRetryDelay()));
            }
            case UNKNOWN -> markDeliveryUnknown(work, gate, observed.message());
            case REJECTED -> {
                resolver.finishFailure(work, current.run(), gate, observed.code(), observed.message());
                return;
            }
        }
        gates.save(gate);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void fail(RunWork work, Candidate expected, String code, String message,
            ExternalGateHttpRequest request, ExternalGateHttpResponse response) {
        var current = lockCurrent(work);
        if (!sameCandidate(current, expected)) return;
        if (request != null) journal.appendExchange(exchange(current.gate(), pollType(current.gate()),
                request, response, "ERROR", code));
        resolver.finishFailure(work, current.run(), current.gate(), code, message);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void timeout(RunWork work) {
        var current = lockCurrent(work);
        if (current != null && current.action() == Action.TIMEOUT) {
            resolver.finishTimeout(work, current.run(), current.gate());
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void reschedulePoll(RunWork work, Candidate expected, PollPending pending, Duration delay,
            ExternalGateHttpRequest request, ExternalGateHttpResponse response, String errorCode) {
        WorkerSchedulerFence.guardTransaction();
        var current = lockCurrent(work);
        if (!sameCandidate(current, expected) || current.action() != Action.POLL) return;
        var gate = current.gate();
        String observation = errorCode == null ? "PENDING" : "ERROR";
        journal.appendExchange(exchange(gate, pollType(gate), request, response, observation, errorCode));
        if (pending != null) {
            gate.setExternalPhase(pending.phase());
            if (pending.locator() != null && !pending.locator().isBlank()) gate.setExternalLocator(pending.locator());
        }
        gate.setPollCount(gate.getPollCount() + 1);
        gate.setNextPollAt(inbox.databaseNow().plus(delay));
        gates.save(gate);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void saveTerminalPoll(RunWork work, Candidate expected, TerminalResult result,
            ExternalGateHttpRequest request, ExternalGateHttpResponse response) {
        WorkerSchedulerFence.guardTransaction();
        savePollResult(work, expected, ExternalGateCallbackResult.polled(result), request, response);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void savePollError(RunWork work, Candidate expected, String code, String message,
            ExternalGateHttpRequest request, ExternalGateHttpResponse response) {
        WorkerSchedulerFence.guardTransaction();
        savePollResult(work, expected,
                ExternalGateCallbackResult.technicalError(code, message, ExternalGateCallbackResult.Source.POLL),
                request, response);
    }

    private void savePollResult(RunWork work, Candidate expected, ExternalGateCallbackResult result,
            ExternalGateHttpRequest request, ExternalGateHttpResponse response) {
        var current = lockCurrent(work);
        if (!sameCandidate(current, expected) || current.action() != Action.POLL) return;
        var gate = current.gate();
        String observation = result.terminal() == null ? "ERROR" : "TERMINAL";
        var exchange = journal.appendExchange(exchange(gate, pollType(gate), request, response, observation, result.errorCode()));
        if (!inbox.saveFirstResult(gate.getId(), exchange.getId(), json.toJson(result))) {
            throw new IllegalStateException("A different result filled the locked External Gate slot");
        }
    }

    private void markDeliveryUnknown(RunWork work, ExternalGateExecutionEntity gate, String reason) {
        gate.setStatus(ExternalGateExecutionStatus.DELIVERY_UNKNOWN);
        gate.setErrorCode("DELIVERY_UNKNOWN");
        audit.appendAuditInCurrentTransaction(work.runId(), work.attemptId(), null,
                "external_gate_delivery_unknown", ActorType.SYSTEM, "runtime",
                json.mapOf("external_gate_id", gate.getId().toString(), "reason",
                        ExternalGateRedactor.cap(ExternalGateRedactor.redactBody(reason), 4096)));
    }

    private Candidate lockCurrent(RunWork work) {
        if (work.attemptId() == null || !queue.lockForTransition(work, RunStatus.WAITING_EXTERNAL_GATE)
                || queue.findOwnedRun(new Identity(work.workerId(), work.incarnationId()), work.runId())
                        .filter(row -> row.status() == RunStatus.WAITING_EXTERNAL_GATE && row.fence().equals(work)).isEmpty()) {
            return null;
        }
        var run = runs.findById(work.runId()).orElseThrow();
        var attempt = attempts.findByIdAndRunId(work.attemptId(), work.runId()).orElse(null);
        if (attempt == null || attempt.getStatus() != NodeExecutionStatus.WAITING_EXTERNAL_GATE
                || !NodeKind.EXTERNAL_GATE.equals(attempt.getNodeKind())
                || (run.usesPerAttemptCheckpoints() && !Boolean.TRUE.equals(attempt.getCurrentLine()))) return null;
        var gate = gates.findByNodeExecutionId(work.attemptId()).flatMap(row -> gates.findByIdForUpdate(row.getId()))
                .filter(row -> work.runId().equals(row.getRunId()) && work.nodeId().equals(row.getNodeId())
                        && work.attemptId().equals(row.getNodeExecutionId())
                        && run.getDebugContinuationEpoch() == row.getDebugContinuationEpoch()).orElse(null);
        if (gate == null || !isActive(gate.getStatus())) return null;
        return new Candidate(run, gate, action(gate));
    }

    private Action action(ExternalGateExecutionEntity gate) {
        if (inbox.findResult(gate.getId()).isPresent()) return Action.APPLY_RESULT;
        var now = inbox.databaseNow();
        if (!now.isBefore(gate.getDeadlineAt())) return Action.TIMEOUT;
        if (gate.getStatus() == ExternalGateExecutionStatus.DISPATCHING) return Action.RECOVER_DISPATCH;
        if (gate.getStatus() == ExternalGateExecutionStatus.DISPATCH_PENDING && due(gate.getNextDispatchAt(), now)) {
            return Action.TRIGGER;
        }
        if (gate.getStatus() == ExternalGateExecutionStatus.WAITING && gate.getCompletionMode() == ExternalGateCompletionMode.POLLING
                && gate.getNextPollAt() != null && due(gate.getNextPollAt(), now)) return Action.POLL;
        return null;
    }

    private static boolean due(Instant at, Instant now) {
        return at == null || !at.isAfter(now);
    }

    private static boolean isActive(ExternalGateExecutionStatus status) {
        return switch (status) {
            case DISPATCH_PENDING, DISPATCHING, WAITING, DELIVERY_UNKNOWN, RESOLVING -> true;
            default -> false;
        };
    }

    private static boolean sameCandidate(Candidate actual, Candidate expected) {
        return actual != null && actual.action() == expected.action() && actual.gate().getId().equals(expected.gate().getId())
                && actual.gate().getResourceVersion() == expected.gate().getResourceVersion();
    }

    private static boolean sameTrigger(Candidate actual, TriggerClaim claim) {
        return actual != null && actual.gate().getStatus() == ExternalGateExecutionStatus.DISPATCHING
                && claim.gateId().equals(actual.gate().getId()) && actual.gate().getDispatchAttempts() == claim.dispatchAttempt();
    }

    private static String pollType(ExternalGateExecutionEntity gate) {
        return "QUEUE".equals(gate.getExternalPhase()) ? "QUEUE_POLL" : "BUILD_POLL";
    }

    private static AppendExchangeRequest exchange(ExternalGateExecutionEntity gate, String type,
            ExternalGateHttpRequest request, ExternalGateHttpResponse response, String observation, String errorCode) {
        return new AppendExchangeRequest(gate.getId(), ExternalGateExchangeDirection.OUTBOUND,
                type, null, request == null ? null : request.method(), request == null ? null : request.url(),
                request == null ? null : request.headers(), request == null ? null : request.body(),
                response == null ? null : response.statusCode(), response == null ? null : response.headers(),
                response == null ? null : response.body(), observation, errorCode, null);
    }
}
