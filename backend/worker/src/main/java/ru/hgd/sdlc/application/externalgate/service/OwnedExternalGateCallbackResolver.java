package ru.hgd.sdlc.application.externalgate.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService.PreparedRevisit;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService.RevisitProgress;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.GateOutcome;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ProtocolException;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort.ExternalGateTransportException;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExchangeRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.OwnedExternalGateCallbackRepository;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.ReworkSessionPolicy;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Runs in the owning dispatcher's per-Run reservation and writer permit. */
@Service
@Conditional(WorkerExecutionMode.V2Schema.class)
public class OwnedExternalGateCallbackResolver {
    private static final Logger log = LoggerFactory.getLogger(OwnedExternalGateCallbackResolver.class);

    private final RunWorkerQueueRepository queue;
    private final ExecutionRunRepository runs;
    private final ExecutionNodeExecutionRepository attempts;
    private final ExternalGateExecutionRepository gates;
    private final ExternalGateExchangeRepository exchanges;
    private final OwnedExternalGateCallbackRepository callbacks;
    private final ExternalGateTerminalDecisionService resolution;
    private final OwnedExternalGateCompletionTxService gateTransactions;
    private final RunNodeTransitionTxService nodeTransitions;
    private final RevisitWorkspaceService workspace;
    private final ObjectMapper objectMapper;
    private final ObjectReader storedResultReader;
    private final JsonPayloads json;
    private final AuditTxService audit;
    private final TransactionTemplate transactions;

    public OwnedExternalGateCallbackResolver(RunWorkerQueueRepository queue, ExecutionRunRepository runs,
            ExecutionNodeExecutionRepository attempts, ExternalGateExecutionRepository gates,
            ExternalGateExchangeRepository exchanges, OwnedExternalGateCallbackRepository callbacks,
            ExternalGateTerminalDecisionService resolution, OwnedExternalGateCompletionTxService gateTransactions, RunNodeTransitionTxService nodeTransitions,
            RevisitWorkspaceService workspace, ObjectMapper objectMapper, JsonPayloads json, AuditTxService audit,
            PlatformTransactionManager transactionManager) {
        this.queue = queue;
        this.runs = runs;
        this.attempts = attempts;
        this.gates = gates;
        this.exchanges = exchanges;
        this.callbacks = callbacks;
        this.resolution = resolution;
        this.gateTransactions = gateTransactions;
        this.nodeTransitions = nodeTransitions;
        this.workspace = workspace;
        this.objectMapper = objectMapper;
        this.storedResultReader = objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        this.json = json;
        this.audit = audit;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void apply(RunWork work) {
        var claim = transactions.execute(transaction -> claimForTerminal(work));
        if (claim == null) return;
        try {
            var completion = prepare(work, claim);
            transactions.executeWithoutResult(transaction -> complete(work, claim, completion));
        } catch (RuntimeException failure) {
            if (isPermanent(failure)) {
                try {
                    transactions.executeWithoutResult(transaction -> crash(work, claim, failure));
                    return;
                } catch (RuntimeException persistenceFailure) {
                    logDeferred(work, persistenceFailure);
                    return;
                }
            }
            logDeferred(work, failure);
        }
    }

    private static boolean isPermanent(RuntimeException failure) {
        if (failure instanceof ProtocolException protocol) return !protocol.isRetryable();
        if (failure instanceof ExternalGateTerminalDecisionService.SecretUnavailableException) {
            for (Throwable cause = failure.getCause(); cause != null; cause = cause.getCause()) {
                if (cause instanceof DataAccessException || cause instanceof TransactionException
                        || cause instanceof SQLException || cause instanceof IOException
                        || cause instanceof ExternalGateTransportException) return false;
            }
            return true;
        }
        return failure instanceof ConflictException || failure instanceof ValidationException
                || failure instanceof NotFoundException || failure instanceof IllegalArgumentException;
    }

    private static void logDeferred(RunWork work, RuntimeException failure) {
        log.warn("External Gate callback application deferred for Run {} ({})", work.runId(),
                failure.getClass().getSimpleName());
    }

    private Claim claimForTerminal(RunWork work) {
        var claim = lockClaim(work);
        if (claim == null) return null;
        // An earlier owner can leave RESOLVING if it exits during evidence preparation. The durable result is unchanged.
        if (claim.gate().getStatus() != ExternalGateExecutionStatus.RESOLVING) {
            claim.gate().setStatus(ExternalGateExecutionStatus.RESOLVING);
            gates.save(claim.gate());
        }
        return claim;
    }

    private Claim lockClaim(RunWork work) {
        if (work.attemptId() == null || !queue.lockForTransition(work, RunStatus.WAITING_EXTERNAL_GATE)
                || !isCurrent(work)) return null;
        var run = runs.findById(work.runId()).orElseThrow();
        var attempt = attempts.findByIdAndRunId(work.attemptId(), work.runId()).orElse(null);
        if (attempt == null || attempt.getStatus() != NodeExecutionStatus.WAITING_EXTERNAL_GATE
                || !NodeKind.EXTERNAL_GATE.equals(attempt.getNodeKind())
                || (run.usesPerAttemptCheckpoints() && !Boolean.TRUE.equals(attempt.getCurrentLine()))) return null;
        var gate = gates.findByNodeExecutionId(work.attemptId())
                .flatMap(value -> gates.findByIdForUpdate(value.getId())).orElse(null);
        if (gate == null) return null;
        var source = gate.getCompletionMode() == ExternalGateCompletionMode.POLLING
                ? ExternalGateCallbackResult.Source.POLL : ExternalGateCallbackResult.Source.CALLBACK;
        if (!matches(work, run, gate, source)) return null;
        var result = callbacks.findResult(gate.getId())
                .map(encoded -> decode(work, gate, source, encoded)).orElse(null);
        return result == null ? null : new Claim(run, gate, result);
    }

    private boolean matches(RunWork work, RunEntity run, ExternalGateExecutionEntity gate,
            ExternalGateCallbackResult.Source source) {
        if (!work.runId().equals(gate.getRunId()) || !work.attemptId().equals(gate.getNodeExecutionId())
                || !Objects.equals(work.nodeId(), gate.getNodeId()) || gate.getDebugContinuationEpoch() != run.getDebugContinuationEpoch()
                || gate.getTerminalExchangeId() == null) {
            return false;
        }
        return switch (gate.getStatus()) {
            case DISPATCH_PENDING, DISPATCHING, WAITING, DELIVERY_UNKNOWN, RESOLVING ->
                    exchanges.findById(gate.getTerminalExchangeId())
                            .filter(exchange -> gate.getId().equals(exchange.getExecutionId()))
                            .filter(exchange -> source == ExternalGateCallbackResult.Source.CALLBACK
                                    ? exchange.getDirection() == ExternalGateExchangeDirection.INBOUND
                                            && Integer.valueOf(202).equals(exchange.getResponseCode())
                                    : exchange.getDirection() == ExternalGateExchangeDirection.OUTBOUND
                                            && ("TERMINAL".equals(exchange.getObservation()) || "ERROR".equals(exchange.getObservation()))
                                            && ("QUEUE_POLL".equals(exchange.getExchangeType())
                                                || "BUILD_POLL".equals(exchange.getExchangeType())))
                            .isPresent();
            default -> false;
        };
    }

    private ExternalGateCallbackResult decode(RunWork work, ExternalGateExecutionEntity gate,
            ExternalGateCallbackResult.Source expectedSource, String encoded) {
        JsonNode version = null;
        try {
            var payload = storedResultReader.readTree(encoded);
            var candidate = payload.path("schema_version");
            if (candidate.isIntegralNumber()) {
                version = candidate;
                if (!version.canConvertToInt() || version.intValue() != ExternalGateCallbackResult.SCHEMA_VERSION) {
                    reportBlockedResult(work, gate, "UNSUPPORTED_SCHEMA_VERSION", version);
                    return null;
                }
                var result = objectMapper.treeToValue(payload, ExternalGateCallbackResult.class);
                if (result.supported() && result.source() == expectedSource) return result;
            }
        } catch (JsonProcessingException malformedResult) {
            // Save a diagnostic without including the stored payload in it.
        }
        reportBlockedResult(work, gate, "INVALID_EXTERNAL_GATE_RESULT", version);
        return null;
    }

    private void reportBlockedResult(RunWork work, ExternalGateExecutionEntity gate, String code, JsonNode version) {
        if (code.equals(gate.getErrorCode())) return;
        gate.setErrorCode(code);
        gates.save(gate);
        audit.appendAuditInCurrentTransaction(work.runId(), work.attemptId(), null, "external_gate_result_blocked",
                ActorType.SYSTEM, "runtime", json.mapOf(
                        "external_gate_id", gate.getId().toString(),
                        "terminal_exchange_id", gate.getTerminalExchangeId().toString(),
                        "diagnostic_code", code,
                        "schema_version", version,
                        "supported_schema_versions", List.of(ExternalGateCallbackResult.SCHEMA_VERSION)));
    }

    private Completion prepare(RunWork work, Claim claim) {
        if (!isCurrent(work)) throw new ConflictException("The External Gate Run changed before resolution");
        var flow = json.parse(claim.run().getFlowSnapshotJson(), FlowModel.class);
        if (claim.result().terminal() == null) {
            return Completion.failure(flow, claim.result().errorCode(), claim.result().errorMessage());
        }
        var node = flow.getNodes().stream().filter(candidate -> work.nodeId().equals(candidate.getId()))
                .findFirst().orElseThrow(() -> new ConflictException("External Gate is absent from the Flow snapshot"));
        var decision = resolution.prepareTerminalDecision(claim.gate(), claim.result().terminal(), true);
        var route = decision.outcome() == GateOutcome.SUCCESS ? TransitionName.ON_SUCCESS : TransitionName.ON_REWORK;
        var handler = node.getHandler(route);
        var target = handler == null ? null : TextUtil.trimToNull(handler.getTransition());
        if (target == null || flow.getNodes().stream().noneMatch(candidate -> target.equals(candidate.getId()))) {
            return Completion.failure(flow, "TRANSITION_NOT_FOUND", "Missing External Gate transition " + route);
        }
        var summary = resolution.buildStepSummary(node, route, claim.result().source().name(), decision);
        if (!TransitionName.ON_REWORK.equals(route)) {
            return new Completion(route, target, summary, decision.reasonCode(), null, null, null, null);
        }
        var maxLoops = handler.getMaxLoopCount();
        if (maxLoops != null && attempts.countByRunIdAndNodeIdAndStatus(work.runId(), work.nodeId(),
                NodeExecutionStatus.SUCCEEDED) >= maxLoops) {
            return Completion.failure(flow, "MAX_LOOP_COUNT_EXCEEDED", "External Gate rework loop exhausted");
        }
        var revisit = new RevisitDecision(work.nodeId(), route, target, !Boolean.FALSE.equals(handler.getKeepChanges()),
                ReworkSessionPolicy.fromApiValue(handler.getSessionPolicy()), null, null);
        if (!isCurrent(work)) throw new ConflictException("The External Gate Run changed before rework");
        var frozen = workspace.freezeRevisit(claim.run(), target, revisit.keepChanges());
        var prepared = workspace.prepareOwnedRevisit(claim.run(), work.attemptId(), target, revisit.keepChanges(),
                frozen, new RevisitProgress(() -> isCurrent(work), (repository, commit) -> {}));
        return new Completion(route, target, summary, decision.reasonCode(), null, null, revisit, prepared);
    }

    private boolean isCurrent(RunWork work) {
        return queue.findOwnedRun(new Identity(work.workerId(), work.incarnationId()), work.runId())
                .filter(run -> run.status() == RunStatus.WAITING_EXTERNAL_GATE && run.fence().equals(work)).isPresent();
    }

    private Claim lockCurrentClaim(RunWork work, Claim expected) {
        var current = lockClaim(work);
        if (current == null || current.gate().getStatus() != ExternalGateExecutionStatus.RESOLVING
                || !current.gate().getId().equals(expected.gate().getId())
                || !current.gate().getTerminalExchangeId().equals(expected.gate().getTerminalExchangeId())
                || !current.result().equals(expected.result())) return null;
        return current;
    }

    private void crash(RunWork work, Claim expected, RuntimeException failure) {
        var current = lockCurrentClaim(work, expected);
        if (current == null) return;
        String reason;
        if (failure instanceof ExternalGateTerminalDecisionService.SecretUnavailableException) {
            reason = "SECRET_UNAVAILABLE: the adapter secret cannot be resolved";
        } else if (failure instanceof ProtocolException protocol) {
            reason = protocol.code() + ": " + protocol.getMessage();
        } else {
            reason = Objects.requireNonNullElse(failure.getMessage(), failure.getClass().getSimpleName());
        }
        reason = ExternalGateRedactor.cap(ExternalGateRedactor.redactBody(reason), 4096);
        var crashed = nodeTransitions.markExternalGateTransitionCrashed(current.run(), work.attemptId(), reason);
        gateTransactions.completeOwnedCallback(current.gate(), null, null, crashed.getErrorCode());
    }

    private void complete(RunWork work, Claim expected, Completion result) {
        var current = lockCurrentClaim(work, expected);
        if (current == null) return;
        if (!nodeTransitions.completeOwnedExternalGate(current.run(), work, result.route(), result.target(), result.summary(),
                result.errorCode(), result.errorMessage(), result.revisit(), result.prepared())) return;
        gateTransactions.completeOwnedCallback(current.gate(), result.route(), result.summary(), result.errorCode());
        if (result.errorCode() == null) {
            audit.appendAuditInCurrentTransaction(work.runId(), work.attemptId(), null, "external_gate_resolved",
                    ActorType.SYSTEM, "runtime", json.mapOf("external_gate_id", current.gate().getId().toString(),
                            "route", result.route(), "resolution_source", current.result().source().name(),
                            "reason_code", result.reasonCode()));
        }
    }

    /** Already fenced by the caller's short owner transaction. */
    void finishFailure(RunWork work, RunEntity run, ExternalGateExecutionEntity gate, String code, String message) {
        var flow = json.parse(run.getFlowSnapshotJson(), FlowModel.class);
        var result = Completion.failure(flow, code, ExternalGateRedactor.cap(ExternalGateRedactor.redactBody(message), 4096));
        if (nodeTransitions.completeOwnedExternalGate(run, work, result.route(), result.target(), null,
                result.errorCode(), result.errorMessage(), null, null)) {
            gateTransactions.completeOwnedCallback(gate, result.route(), null, code);
        }
    }

    /** Already fenced by the caller and checked against the database deadline with no saved result. */
    void finishTimeout(RunWork work, RunEntity run, ExternalGateExecutionEntity gate) {
        var flow = json.parse(run.getFlowSnapshotJson(), FlowModel.class);
        var node = flow.getNodes().stream().filter(candidate -> work.nodeId().equals(candidate.getId()))
                .findFirst().orElseThrow(() -> new ConflictException("External Gate is absent from the Flow snapshot"));
        var handler = node.getHandler(TransitionName.ON_TIMEOUT);
        var target = handler == null ? null : TextUtil.trimToNull(handler.getTransition());
        if (target == null || flow.getNodes().stream().noneMatch(candidate -> target.equals(candidate.getId()))) {
            finishFailure(work, run, gate, "TRANSITION_NOT_FOUND", "Missing External Gate timeout transition");
            return;
        }
        var summary = resolution.buildTimeoutSummary(gate);
        if (nodeTransitions.completeOwnedExternalGate(run, work, TransitionName.ON_TIMEOUT, target, summary,
                null, null, null, null)) {
            gateTransactions.completeOwnedCallback(gate, TransitionName.ON_TIMEOUT, summary, null);
            audit.appendAuditInCurrentTransaction(work.runId(), work.attemptId(), null, "external_gate_timed_out",
                    ActorType.SYSTEM, "runtime", json.mapOf("external_gate_id", gate.getId().toString(),
                            "deadline_at", gate.getDeadlineAt().toString(),
                            "error_code", "EXTERNAL_GATE_DEADLINE",
                            "error_message", "External gate did not complete before deadline"));
        }
    }

    private record Claim(RunEntity run, ExternalGateExecutionEntity gate, ExternalGateCallbackResult result) {}

    private record Completion(String route, String target, String summary, String reasonCode, String errorCode,
            String errorMessage, RevisitDecision revisit, PreparedRevisit prepared) {
        static Completion failure(FlowModel flow, String code, String message) {
            return new Completion(TransitionName.IMPLICIT_FAILURE, TextUtil.trimToNull(flow.getFailureNodeId()),
                    null, null, code, message, null, null);
        }
    }
}
