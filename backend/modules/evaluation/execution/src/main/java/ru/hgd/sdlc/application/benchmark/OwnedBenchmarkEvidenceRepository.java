package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns.Source;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Owns evidence lease and case transitions. Physical collection runs in the registered Worker. */
@RequiredArgsConstructor
public class OwnedBenchmarkEvidenceRepository {
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactions;
    private final WorkerRegistryRepository registry;

    public record Case(UUID id, UUID benchmarkRunId, int ordinal, UUID projectId, UUID sourceId, UUID candidateId,
                       String manifestJson, String configJson) {}

    public record Claim(Case item, Identity owner, UUID token) {}

    public record SavedEvidence(String root, String manifest, String hash) {}

    public record CollectedEvidence(String root, String manifest, String hash, String metrics) {}

    public List<Case> pending(String workerId) {
        return jdbc.query("""
                SELECT c.id, c.benchmark_run_id, c.ordinal, r.project_id, c.source_run_id, c.candidate_run_id,
                    c.source_manifest_json, r.config_json
                FROM benchmark_run_cases c JOIN benchmark_runs r ON r.id=c.benchmark_run_id
                WHERE c.worker_id=? AND r.status='RUNNING' AND c.status IN ('EVIDENCE_PENDING','EVIDENCE_COLLECTING')
                    AND (c.dispatch_lease_until IS NULL OR c.dispatch_lease_until <= clock_timestamp())
                ORDER BY r.started_at, c.ordinal, c.id
                """, (row, index) -> new Case(row.getObject("id", UUID.class), row.getObject("benchmark_run_id", UUID.class),
                row.getInt("ordinal"), row.getObject("project_id", UUID.class), row.getObject("source_run_id", UUID.class),
                row.getObject("candidate_run_id", UUID.class), row.getString("source_manifest_json"),
                row.getString("config_json")), workerId);
    }

    public SavedEvidence savedEvidence(UUID caseId) {
        return jdbc.query("""
                SELECT root_path, manifest_json, manifest_sha256 FROM benchmark_case_evidence WHERE run_case_id=?
                """, (row, index) -> new SavedEvidence(row.getString(1), row.getString(2), row.getString(3)),
                caseId).stream().findFirst().orElse(null);
    }

    public Map<String, Object> processMetrics(UUID sourceId, UUID candidateId) {
        return BenchmarkProcessMetrics.collect(jdbc, sourceId, candidateId);
    }

    public boolean claim(Claim claim) {
        Case item = claim.item();
        return Boolean.TRUE.equals(new TransactionTemplate(transactions).execute(ignored ->
                lockOwnerAndParent(claim) && jdbc.update("""
                        UPDATE benchmark_run_cases SET status='EVIDENCE_COLLECTING', dispatch_token=?,
                            dispatch_lease_until=clock_timestamp() + interval '30' minute, resource_version=resource_version+1
                        WHERE id=? AND benchmark_run_id=? AND worker_id=?
                            AND source_run_id IS NOT DISTINCT FROM ? AND candidate_run_id IS NOT DISTINCT FROM ?
                            AND status IN ('EVIDENCE_PENDING','EVIDENCE_COLLECTING')
                            AND (dispatch_lease_until IS NULL OR dispatch_lease_until <= clock_timestamp())
                        """, claim.token(), item.id(), item.benchmarkRunId(), claim.owner().workerId(),
                        item.sourceId(), item.candidateId()) == 1));
    }

    private boolean lockOwnerAndParent(Claim claim) {
        return registry.lockReadyIncarnations(Set.of(claim.owner())) && !jdbc.queryForList("""
                SELECT id FROM benchmark_runs WHERE id=? AND project_id=? AND status='RUNNING' FOR UPDATE
                """, UUID.class, claim.item().benchmarkRunId(), claim.item().projectId()).isEmpty();
    }

    private static final String CURRENT_CASE = """
            c.id=? AND c.benchmark_run_id=? AND c.worker_id=?
            AND c.source_run_id IS NOT DISTINCT FROM ? AND c.candidate_run_id IS NOT DISTINCT FROM ?
            AND c.status='EVIDENCE_COLLECTING' AND c.dispatch_token=? AND c.dispatch_lease_until > clock_timestamp()
            """;

    private Object[] currentArguments(Claim claim) {
        Case item = claim.item();
        return new Object[]{item.id(), item.benchmarkRunId(), claim.owner().workerId(),
                item.sourceId(), item.candidateId(), claim.token()};
    }

    public boolean isCurrent(Claim claim) {
        var args = new ArrayList<Object>(List.of(claim.owner().incarnationId()));
        Collections.addAll(args, currentArguments(claim));
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM benchmark_run_cases c
                    JOIN benchmark_runs b ON b.id=c.benchmark_run_id
                    JOIN run_workers w ON w.worker_id=c.worker_id
                    WHERE b.status='RUNNING' AND w.state='READY' AND w.incarnation_id=? AND
                """ + CURRENT_CASE + ")", Boolean.class, args.toArray()));
    }

    public void publish(Claim claim, CollectedEvidence frozen, Source source, Source candidate) {
        new TransactionTemplate(transactions).executeWithoutResult(ignored -> {
            if (!lockCurrent(claim)) return;
            UUID caseId = claim.item().id();
            if (jdbc.queryForList("SELECT id FROM benchmark_case_evidence WHERE run_case_id=?", UUID.class, caseId).isEmpty()) {
                jdbc.update("""
                        INSERT INTO benchmark_case_evidence(id, run_case_id, root_path, manifest_json, manifest_sha256, created_at)
                        VALUES(?,?,?,?,?,clock_timestamp())
                        """, UUID.randomUUID(), caseId, frozen.root(), frozen.manifest(), frozen.hash());
            }
            var storedMetrics = jdbc.queryForList("SELECT metrics_json FROM benchmark_process_metrics WHERE run_case_id=?",
                    String.class, caseId);
            if (storedMetrics.isEmpty()) {
                jdbc.update("""
                        INSERT INTO benchmark_process_metrics(id, run_case_id, metrics_json, computed_at)
                        VALUES(?,?,?,clock_timestamp())
                        """, UUID.randomUUID(), caseId, frozen.metrics());
            } else if (!frozen.metrics().equals(storedMetrics.getFirst())) {
                throw new IllegalStateException("Frozen evidence metrics differ from the database");
            }
            int updated = jdbc.update("""
                    UPDATE benchmark_run_cases SET status='JUDGING', judge_status='PENDING',
                        availability_status='HEALTHY', health_reason=NULL, health_checked_at=clock_timestamp(),
                        error_code=NULL, error_message=NULL, dispatch_token=NULL, dispatch_lease_until=NULL,
                        resource_version=resource_version+1
                    WHERE id=? AND dispatch_lease_until > clock_timestamp()
                      AND EXISTS(SELECT 1 FROM runs WHERE id=? AND worker_id=? AND project_id=?
                          AND status='COMPLETED' AND cleared_at IS NULL AND resource_version=? AND workspace_root=?)
                      AND EXISTS(SELECT 1 FROM runs WHERE id=? AND worker_id=? AND project_id=?
                          AND status='COMPLETED' AND cleared_at IS NULL AND resource_version=? AND workspace_root=?)
                    """, caseId, source.id(), claim.owner().workerId(), claim.item().projectId(),
                    source.resourceVersion(), source.workspaceRoot(), candidate.id(), claim.owner().workerId(),
                    claim.item().projectId(), candidate.resourceVersion(), candidate.workspaceRoot());
            if (updated != 1) throw new RunWorkerUnavailableException("The benchmark evidence claim is no longer current");
        });
    }

    private boolean lockCurrent(Claim claim) {
        return lockOwnerAndParent(claim) && !jdbc.queryForList(
                "SELECT c.id FROM benchmark_run_cases c WHERE " + CURRENT_CASE + " FOR UPDATE", UUID.class,
                currentArguments(claim)).isEmpty();
    }

    public void fail(Claim claim, String failure) {
        String reason = failure == null || failure.isBlank() ? "Evidence collection failed" : failure;
        new TransactionTemplate(transactions).executeWithoutResult(ignored -> {
            if (!lockCurrent(claim)) return;
            int updated = jdbc.update("""
                    UPDATE benchmark_run_cases SET status='EVIDENCE_FAILED', judge_status='NOT_RUN',
                        error_code='EVIDENCE_FAILED', error_message=?, availability_status='UNAVAILABLE',
                        health_reason=?, health_checked_at=clock_timestamp(), finished_at=clock_timestamp(),
                        dispatch_token=NULL, dispatch_lease_until=NULL, resource_version=resource_version+1
                    WHERE id=? AND dispatch_lease_until > clock_timestamp()
                    """, reason, reason, claim.item().id());
            if (updated == 1) BenchmarkRunCompletion.finishParentIfTerminal(jdbc, claim.item().benchmarkRunId());
        });
    }
}
