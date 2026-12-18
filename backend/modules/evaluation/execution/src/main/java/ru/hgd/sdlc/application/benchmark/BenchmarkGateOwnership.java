package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerFence;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class BenchmarkGateOwnership {
    private static final String OPEN_GATES = """
            FROM benchmark_run_cases c
            JOIN benchmark_runs b ON b.id=c.benchmark_run_id
            JOIN runs r ON r.id=c.candidate_run_id AND r.worker_id=c.worker_id
            JOIN gate_instances g ON g.run_id=r.id AND g.node_id=r.current_node_id
            WHERE c.worker_id=? AND c.status IN ('RUNNING','ASSISTANCE_REQUIRED')
                AND b.status='RUNNING' AND b.gate_mode='AUTOMATIC'
                AND c.candidate_run_uuid=r.id AND r.launch_source='BENCHMARK'
                AND r.status='WAITING_GATE' AND r.cleared_at IS NULL AND r.queued_gate_id IS NULL
                AND g.closed_at IS NULL AND g.node_execution_id=(
                    SELECT n.id FROM node_executions n WHERE n.run_id=r.id AND n.node_id=r.current_node_id
                    ORDER BY n.attempt_no DESC, n.id DESC LIMIT 1
                )
            """;

    private final JdbcTemplate jdbc;
    private final WorkerRegistryRepository registry;

    public record GateTarget(UUID caseId, UUID benchmarkRunId, UUID candidateId, UUID gateId,
                             long gateVersion, GateKind kind) {}

    List<GateTarget> pending(String workerId) {
        return jdbc.query("""
                SELECT c.id, b.id, r.id, g.id, g.resource_version, g.gate_kind
                """ + OPEN_GATES + """
                AND ((g.gate_kind='HUMAN_APPROVAL' AND g.status='AWAITING_ASSIGNEE_DECISION')
                  OR (g.gate_kind IN ('HUMAN_INPUT','AI_CLARIFICATION') AND g.status='AWAITING_INPUT'
                    AND (c.status<>'ASSISTANCE_REQUIRED' OR c.assistance_gate_id IS DISTINCT FROM g.id)))
                ORDER BY g.opened_at, g.id
                """, (row, index) -> new GateTarget(row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                row.getObject(3, UUID.class), row.getObject(4, UUID.class), row.getLong(5),
                GateKind.valueOf(row.getString(6))), workerId);
    }

    /** Reject a replay if the calling worker no longer owns the case. */
    public void requireAssigned(GateTarget target, Identity owner) {
        if (!Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM benchmark_run_cases c JOIN run_workers w ON w.worker_id=c.worker_id
                    WHERE c.id=? AND c.benchmark_run_id=? AND c.candidate_run_id=? AND c.candidate_run_uuid=?
                        AND c.worker_id=? AND w.incarnation_id=? AND w.state IN ('READY','DRAINING'))
                """, Boolean.class, target.caseId(), target.benchmarkRunId(), target.candidateId(),
                target.candidateId(), owner.workerId(), owner.incarnationId()))) {
            throw new RunWorkerUnavailableException("The benchmark case worker is unavailable");
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockAutomaticCase(GateTarget target, Identity owner) {
        WorkerSchedulerFence.guardTransaction();
        if (!registry.lockCurrentIncarnation(owner) || registry.findByWorkerId(owner.workerId())
                .filter(row -> row.state() == State.READY || row.state() == State.DRAINING).isEmpty()) {
            throw new RunWorkerUnavailableException("The benchmark case worker is unavailable");
        }
        var parent = jdbc.queryForList("""
                SELECT id FROM benchmark_runs WHERE id=? AND status='RUNNING' AND gate_mode='AUTOMATIC' FOR UPDATE
                """, UUID.class, target.benchmarkRunId());
        var cases = parent.isEmpty() ? List.<UUID>of() : jdbc.queryForList("""
                SELECT c.id FROM benchmark_run_cases c JOIN runs r ON r.id=c.candidate_run_id
                WHERE c.id=? AND c.benchmark_run_id=? AND c.worker_id=?
                    AND c.candidate_run_id=? AND c.candidate_run_uuid=r.id AND r.worker_id=c.worker_id
                    AND r.launch_source='BENCHMARK' AND r.schedule_id IS NULL
                    AND c.status IN ('RUNNING','ASSISTANCE_REQUIRED')
                FOR UPDATE OF c
                """, UUID.class, target.caseId(), target.benchmarkRunId(), owner.workerId(), target.candidateId());
        if (cases.isEmpty()) {
            throw new ConflictException("The automatic benchmark case changed");
        }
    }

    @Transactional
    public void requestAssistance(GateTarget target, Identity owner) {
        if (target.kind() != GateKind.HUMAN_INPUT && target.kind() != GateKind.AI_CLARIFICATION) {
            throw new ConflictException("This benchmark Gate does not accept a human response");
        }
        lockAutomaticCase(target, owner);
        var candidate = jdbc.queryForList("""
                SELECT id FROM runs WHERE id=? AND worker_id=? AND status='WAITING_GATE' FOR UPDATE
                """, UUID.class, target.candidateId(), owner.workerId());
        if (candidate.isEmpty()) {
            return;
        }
        var gate = jdbc.queryForList("SELECT g.id " + OPEN_GATES + """
                AND c.id=? AND g.id=? AND g.resource_version=? AND g.gate_kind=? AND g.status='AWAITING_INPUT'
                FOR UPDATE OF g
                """, UUID.class, owner.workerId(), target.caseId(), target.gateId(), target.gateVersion(),
                target.kind().name());
        if (gate.isEmpty()) {
            return;
        }
        String reason = target.kind() == GateKind.AI_CLARIFICATION ? "AI clarification requires a human answer"
                : "Required human input cannot be generated from a validated default";
        jdbc.update("""
                UPDATE benchmark_run_cases
                SET status='ASSISTANCE_REQUIRED', assistance_gate_id=?, health_reason=?,
                    resource_version=resource_version+1
                WHERE id=? AND (status<>'ASSISTANCE_REQUIRED' OR assistance_gate_id IS DISTINCT FROM ?)
                """, target.gateId(), reason, target.caseId(), target.gateId());
    }
}
