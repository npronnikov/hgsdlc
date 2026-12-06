package ru.hgd.sdlc.lab.runtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCommentRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.GateReviewCycleStatus;
import ru.hgd.sdlc.domain.execution.GateReviewVerdict;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ClusterReviewOutcomeService {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ExecutionRunRepository runs;
    private final ExecutionGateInstanceRepository gates;
    private final GateReviewCycleRepository cycles;
    private final GateReviewCommentRepository comments;
    private final WorkerRegistryService registry;
    private final ObjectProvider<ClusterGateService> acceptedGates;
    private final ObjectProvider<RunWorkerApplicationService> workers;

    /** Caller already holds Run -> Gate -> cycle guards in the receipt transaction. No filesystem I/O. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void acceptInTransaction(UUID gateId, UUID cycleId) {
        var gate = gates.findById(gateId).orElseThrow();
        var run = runs.findById(gate.getRunId()).orElseThrow();
        var cycle = cycles.findById(cycleId).orElseThrow();
        if (cycle.getStatus() != GateReviewCycleStatus.COMPLETED_UNANIMOUS
                || run.getStatus() != RunStatus.WAITING_GATE || !cycle.getGateId().equals(gateId)) {
            throw new ConflictException("Review outcome is not ready for acceptance");
        }
        var actor = new GateDecisionExecution(ActorType.SYSTEM, "gate-review-system", cycleId,
                cycle.getResourceVersion(), cycle.getInitiatedByUserId(), cycle.getInitiatedByUsername());
        AcceptedReworkSnapshot rework = null;
        try {
            if (cycle.getInitialVerdict() == GateReviewVerdict.REWORK) {
                rework = acceptedGates.getObject().freezeReviewRework(run, gate,
                        json.readValue(cycle.getInitialDecisionPayloadJson(), ReworkGateCommand.class), actor);
            }
            var included = comments.findByGateIdOrderByCreatedAtAscIdAsc(gateId);
            var discussion = json.valueToTree(Map.of(
                    "roots", db.queryForList("SELECT * FROM gate_review_comments WHERE gate_id=? ORDER BY created_at,id", gateId),
                    "replies", db.queryForList("SELECT * FROM gate_review_replies WHERE gate_id=? ORDER BY created_at,id", gateId)));
            var snapshot = new AcceptedReviewOutcome(cycleId, cycle.getResourceVersion(), cycle.getInitialVerdict(),
                    cycle.getInitialDecisionPayloadJson(), rework,
                    included.stream().map(ru.hgd.sdlc.domain.execution.GateReviewCommentEntity::getId).toList(),
                    discussion, gate.getNodeExecutionId(), run.getAssignmentVersion());
            String body = json.writeValueAsString(snapshot);
            UUID key = UUID.nameUUIDFromBytes(("review-outcome:" + cycleId + ":" + cycle.getResourceVersion())
                    .getBytes(StandardCharsets.UTF_8));
            db.update("""
                    INSERT INTO run_gate_request(id,run_id,gate_id,request_key,actor_id,ingress_worker,action,
                        expected_gate_version,discussion_version,request_hash,request_json,state)
                    VALUES (?,?,?,?,?,?,'REVIEW_OUTCOME',?,?,?,?, 'ACCEPTED')
                    """, UUID.randomUUID(), run.getId(), gateId, key, cycle.getInitiatedByUserId(), registry.workerId(),
                    gate.getResourceVersion(), rework == null ? 0 : rework.discussionVersion(), ChecksumUtil.sha256(body), body);
            run.setPendingGateId(gateId);
            run.setQueuedReason("review_outcome");
            run.setQueuedAt(Instant.now());
            run.setStatus(RunStatus.QUEUED);
            runs.save(run);
            registry.trace(run.getId(), "review_outcome_accepted", "cycle_id=" + cycleId + "; queue and vote share one transaction");
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { workers.getObject().wake(run.getId()); }
            });
        } catch (JsonProcessingException malformed) {
            throw new IllegalStateException("Cannot freeze review outcome", malformed);
        }
    }
}
