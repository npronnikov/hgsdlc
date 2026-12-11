package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Conditional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.PreparedRunCreation;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceManifest;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.project.ProjectArchivedException;
import ru.hgd.sdlc.domain.project.ProjectStatus;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
@Conditional(WorkerExecutionMode.V2Schema.class)
class OwnedBenchmarkDispatchRepository {
    private final JdbcTemplate jdbc;
    private final ProjectRepository projects;
    private final WorkerRegistryRepository registry;
    private final RunStateTxService runState;

    record PendingCase(UUID id, UUID benchmarkRunId, UUID sourceRunId, UUID candidateRunId, String manifestJson,
                       String featureRequest, String challengerFlow, UUID projectId, String configJson) {}

    record Claim(UUID caseId, UUID benchmarkRunId, Identity owner, UUID candidateRunId, UUID token) {}

    record ActiveCase(UUID id, UUID benchmarkRunId) {}

    private record CaseLinks(UUID sourceRunId, UUID candidateRunId, UUID candidateRunUuid) {}

    private record CandidateStatus(String caseStatus, String status, String errorCode, String errorMessage) {}

    List<PendingCase> pending(String workerId) {
        return jdbc.query("""
                SELECT c.id, c.benchmark_run_id, c.source_run_id, c.candidate_run_id, c.source_manifest_json,
                    c.feature_request, b.challenger_flow, b.project_id, b.config_json
                FROM benchmark_run_cases c JOIN benchmark_runs b ON b.id=c.benchmark_run_id
                WHERE c.worker_id=? AND b.status='RUNNING' AND c.status IN ('PENDING','PREPARING')
                    AND (c.dispatch_lease_until IS NULL OR c.dispatch_lease_until <= clock_timestamp())
                ORDER BY b.started_at, c.ordinal, c.id
                """, (row, index) -> new PendingCase(row.getObject("id", UUID.class),
                row.getObject("benchmark_run_id", UUID.class), row.getObject("source_run_id", UUID.class),
                row.getObject("candidate_run_id", UUID.class), row.getString("source_manifest_json"),
                row.getString("feature_request"), row.getString("challenger_flow"),
                row.getObject("project_id", UUID.class), row.getString("config_json")), workerId);
    }

    @Transactional
    public Optional<Claim> claim(PendingCase item, Identity owner, PreparedRunCreation creation) {
        var project = projects.lockById(item.projectId()).orElse(null);
        if (project == null || !registry.lockReadyIncarnations(Set.of(owner))) {
            return Optional.empty();
        }
        boolean active = project.getStatus() == ProjectStatus.ACTIVE;
        var persist = active && creation != null ? creation.persistenceWithLockedWorkers() : null;
        if (!lockParent(item.benchmarkRunId(), item.projectId())) {
            return Optional.empty();
        }
        var links = jdbc.query("""
                SELECT source_run_id, candidate_run_id, candidate_run_uuid FROM benchmark_run_cases
                WHERE id=? AND benchmark_run_id=? AND worker_id=? AND status IN ('PENDING','PREPARING')
                    AND (dispatch_lease_until IS NULL OR dispatch_lease_until <= clock_timestamp())
                FOR UPDATE
                """, (row, index) -> new CaseLinks(row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                row.getObject(3, UUID.class)), item.id(), item.benchmarkRunId(), owner.workerId()).stream().findFirst();
        if (links.isEmpty()) {
            return Optional.empty();
        }
        var current = links.orElseThrow();
        if (item.sourceRunId() == null || !item.sourceRunId().equals(current.sourceRunId())
                || !sourceOwnedBy(item, owner)) {
            return Optional.empty();
        }

        UUID candidate = current.candidateRunId();
        if (candidate == null) {
            if (creation == null || current.candidateRunUuid() != null) {
                return Optional.empty();
            }
            if (!active) {
                throw new ProjectArchivedException(item.projectId());
            }
            candidate = persist.get().getId();
        } else if (!candidate.equals(current.candidateRunUuid()) || !candidateCreatedOnOwner(candidate, item, owner)) {
            return Optional.empty();
        }

        UUID token = UUID.randomUUID();
        jdbc.update("""
                UPDATE benchmark_run_cases
                SET status='PREPARING', candidate_status='CREATED', candidate_run_id=?, candidate_run_uuid=?,
                    dispatch_token=?, dispatch_lease_until=clock_timestamp() + interval '15 minutes',
                    resource_version=resource_version+1
                WHERE id=?
                """, candidate, candidate, token, item.id());
        return Optional.of(new Claim(item.id(), item.benchmarkRunId(), owner, candidate, token));
    }

    @Transactional
    public void cancelUnstartedCasesForArchivedProject(UUID benchmarkRunId, UUID projectId, Identity owner) {
        if (projects.lockById(projectId).filter(project -> project.getStatus() == ProjectStatus.ARCHIVED).isEmpty()
                || !registry.lockReadyIncarnations(Set.of(owner)) || !lockParent(benchmarkRunId, projectId)) {
            return;
        }
        jdbc.update("""
                UPDATE benchmark_run_cases
                SET status='CANCELLED', error_code=?, error_message='Project was archived',
                    dispatch_token=NULL, dispatch_lease_until=NULL, finished_at=clock_timestamp(),
                    resource_version=resource_version+1
                WHERE benchmark_run_id=? AND status='PENDING'
                    AND candidate_run_id IS NULL AND candidate_run_uuid IS NULL
                """, ProjectArchivedException.CODE, benchmarkRunId);
        finishParentIfTerminal(benchmarkRunId);
    }

    private boolean sourceOwnedBy(PendingCase item, Identity owner) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM runs WHERE id=? AND project_id=? AND worker_id=?
                    AND status='COMPLETED' AND cleared_at IS NULL)
                """, Boolean.class, item.sourceRunId(), item.projectId(), owner.workerId()));
    }

    private boolean candidateCreatedOnOwner(UUID candidate, PendingCase item, Identity owner) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM runs WHERE id=? AND project_id=? AND worker_id=?
                    AND status='CREATED' AND launch_source='BENCHMARK' AND cleared_at IS NULL)
                """, Boolean.class, candidate, item.projectId(), owner.workerId()));
    }

    private boolean lockParent(UUID id, UUID projectId) {
        if (projectId == null) {
            return !jdbc.queryForList("""
                    SELECT id FROM benchmark_runs WHERE id=? AND status='RUNNING' FOR UPDATE
                    """, UUID.class, id).isEmpty();
        }
        return !jdbc.queryForList("""
                SELECT id FROM benchmark_runs WHERE id=? AND project_id=? AND status='RUNNING' FOR UPDATE
                """, UUID.class, id, projectId).isEmpty();
    }

    boolean isCurrent(Claim claim, RunWork work) {
        if (!matchesWork(claim, work)) {
            return false;
        }
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(
                    SELECT 1 FROM benchmark_run_cases c
                    JOIN benchmark_runs b ON b.id=c.benchmark_run_id
                    JOIN run_workers w ON w.worker_id=c.worker_id
                    JOIN runs r ON r.id=c.candidate_run_id AND r.worker_id=c.worker_id
                    WHERE c.id=? AND b.id=? AND b.status='RUNNING' AND c.worker_id=?
                      AND w.state='READY' AND w.incarnation_id=? AND c.candidate_run_id=?
                      AND c.candidate_run_uuid=r.id AND c.status='PREPARING' AND c.dispatch_token=?
                      AND c.dispatch_lease_until > clock_timestamp() AND r.status='CREATED' AND r.resource_version=?
                )
                """, Boolean.class, claim.caseId(), claim.benchmarkRunId(), claim.owner().workerId(),
                claim.owner().incarnationId(), claim.candidateRunId(), claim.token(), work.resourceVersion()));
    }

    @Transactional
    public boolean ready(Claim claim, RunWork work, RunWorkspaceManifest manifest) {
        if (!lockClaim(claim, work) || !runState.publishBenchmarkWorkspaceReady(work, manifest)) {
            return false;
        }
        if (jdbc.update("""
                UPDATE benchmark_run_cases
                SET status='RUNNING', candidate_status='QUEUED', started_at=clock_timestamp(),
                    dispatch_token=NULL, dispatch_lease_until=NULL, resource_version=resource_version+1
                WHERE id=? AND dispatch_lease_until > clock_timestamp()
                """, claim.caseId()) != 1) {
            throw new RunWorkerUnavailableException("The benchmark preparation lease expired");
        }
        return true;
    }

    @Transactional
    public void failPreparation(Claim claim, RunWork work, String message) {
        if (!lockClaim(claim, work)
                || !runState.failOwnedWorkspacePreparation(work, "BENCHMARK_PREPARATION_FAILED", message)) {
            return;
        }
        if (jdbc.update("""
                UPDATE benchmark_run_cases
                SET status='FAILED', candidate_status='FAILED', error_code='PREPARATION_FAILED', error_message=?,
                    dispatch_token=NULL, dispatch_lease_until=NULL, finished_at=clock_timestamp(),
                    resource_version=resource_version+1
                WHERE id=? AND dispatch_lease_until > clock_timestamp()
                """, message, claim.caseId()) != 1) {
            throw new RunWorkerUnavailableException("The benchmark preparation lease expired");
        }
        finishParentIfTerminal(claim.benchmarkRunId());
    }

    private boolean lockClaim(Claim claim, RunWork work) {
        if (!matchesWork(claim, work) || !registry.lockReadyIncarnations(Set.of(claim.owner()))
                || !lockParent(claim.benchmarkRunId(), null)) {
            return false;
        }
        var current = jdbc.queryForList("""
                SELECT id FROM benchmark_run_cases
                WHERE id=? AND benchmark_run_id=? AND worker_id=? AND candidate_run_id=? AND candidate_run_uuid=?
                    AND status='PREPARING' AND dispatch_token=? AND dispatch_lease_until > clock_timestamp()
                FOR UPDATE
                """, UUID.class, claim.caseId(), claim.benchmarkRunId(), claim.owner().workerId(),
                claim.candidateRunId(), claim.candidateRunId(), claim.token());
        return !current.isEmpty();
    }

    @Transactional
    public void failMissingSource(PendingCase item, Identity owner) {
        if (!registry.lockReadyIncarnations(Set.of(owner)) || !lockParent(item.benchmarkRunId(), item.projectId())) {
            return;
        }
        int failed = jdbc.update("""
                UPDATE benchmark_run_cases
                SET status='FAILED', error_code='SOURCE_PURGED', error_message='Source Run was explicitly purged',
                    finished_at=clock_timestamp(), resource_version=resource_version+1
                WHERE id=? AND benchmark_run_id=? AND worker_id=? AND source_run_id IS NULL
                    AND candidate_run_uuid IS NULL AND status='PENDING'
                """, item.id(), item.benchmarkRunId(), owner.workerId());
        if (failed == 1) {
            finishParentIfTerminal(item.benchmarkRunId());
        }
    }

    @Transactional
    public void failUnstartedPreparation(PendingCase item, Identity owner, String message) {
        if (!registry.lockReadyIncarnations(Set.of(owner)) || !lockParent(item.benchmarkRunId(), item.projectId())) {
            return;
        }
        int failed = jdbc.update("""
                UPDATE benchmark_run_cases
                SET status='FAILED', error_code='PREPARATION_FAILED', error_message=?,
                    dispatch_token=NULL, dispatch_lease_until=NULL, finished_at=clock_timestamp(),
                    resource_version=resource_version+1
                WHERE id=? AND benchmark_run_id=? AND worker_id=? AND status='PENDING'
                    AND candidate_run_id IS NULL AND candidate_run_uuid IS NULL
                    AND (dispatch_lease_until IS NULL OR dispatch_lease_until <= clock_timestamp())
                """, message, item.id(), item.benchmarkRunId(), owner.workerId());
        if (failed == 1) {
            finishParentIfTerminal(item.benchmarkRunId());
        }
    }

    List<ActiveCase> active(String workerId) {
        return jdbc.query("""
                SELECT c.id, c.benchmark_run_id FROM benchmark_run_cases c
                LEFT JOIN runs r ON r.id=c.candidate_run_id AND r.worker_id=c.worker_id
                WHERE c.worker_id=? AND c.candidate_run_uuid IS NOT NULL
                    AND c.status IN ('PREPARING','RUNNING','ASSISTANCE_REQUIRED')
                    AND (r.id IS NULL OR c.candidate_status IS DISTINCT FROM r.status)
                """, (row, index) -> new ActiveCase(row.getObject(1, UUID.class), row.getObject(2, UUID.class)),
                workerId);
    }

    @Transactional
    public void syncCandidate(ActiveCase item, Identity owner) {
        if (!registry.lockReadyIncarnations(Set.of(owner)) || !lockParent(item.benchmarkRunId(), null)) {
            return;
        }
        var observed = jdbc.query("""
                SELECT c.status, coalesce(r.status,'FAILED'),
                    CASE WHEN r.id IS NULL THEN 'CANDIDATE_PURGED' ELSE r.error_code END,
                    CASE WHEN r.id IS NULL THEN 'Candidate Run was explicitly purged' ELSE r.error_message END
                FROM benchmark_run_cases c
                LEFT JOIN runs r ON r.id=c.candidate_run_id AND r.worker_id=c.worker_id
                WHERE c.id=? AND c.benchmark_run_id=? AND c.worker_id=? AND c.candidate_run_uuid IS NOT NULL
                    AND c.status IN ('PREPARING','RUNNING','ASSISTANCE_REQUIRED')
                    AND (r.id IS NULL OR c.candidate_status IS DISTINCT FROM r.status)
                FOR UPDATE OF c
                """, (row, index) -> new CandidateStatus(row.getString(1), row.getString(2),
                row.getString(3), row.getString(4)), item.id(), item.benchmarkRunId(), owner.workerId());
        if (observed.isEmpty()) {
            return;
        }
        var candidate = observed.getFirst();
        String next = switch (candidate.status()) {
            case "COMPLETED" -> "EVIDENCE_PENDING";
            case "FAILED", "CANCELLED", "CRASHED" -> candidate.status();
            case "WAITING_GATE" -> candidate.caseStatus();
            default -> "ASSISTANCE_REQUIRED".equals(candidate.caseStatus()) ? "RUNNING" : candidate.caseStatus();
        };
        jdbc.update("""
                UPDATE benchmark_run_cases SET status=?, candidate_status=?,
                    dispatch_token=CASE WHEN status<>? THEN NULL ELSE dispatch_token END,
                    dispatch_lease_until=CASE WHEN status<>? THEN NULL ELSE dispatch_lease_until END,
                    finished_at=CASE WHEN status<>? AND ? IN ('EVIDENCE_PENDING','FAILED','CANCELLED','CRASHED')
                        THEN clock_timestamp() ELSE finished_at END,
                    assistance_gate_id=CASE WHEN ?='ASSISTANCE_REQUIRED' THEN assistance_gate_id ELSE NULL END,
                    health_reason=CASE WHEN status='ASSISTANCE_REQUIRED' AND ?<>'ASSISTANCE_REQUIRED'
                        THEN NULL ELSE health_reason END,
                    error_code=?, error_message=?, resource_version=resource_version+1
                WHERE id=?
                """, next, candidate.status(), next, next, next, next, next, next,
                candidate.errorCode(), candidate.errorMessage(), item.id());
        if (!candidate.caseStatus().equals(next)) {
            finishParentIfTerminal(item.benchmarkRunId());
        }
    }

    void finishParentIfTerminal(UUID benchmarkRunId) {
        finishParentIfTerminal(jdbc, benchmarkRunId);
    }

    static void finishParentIfTerminal(JdbcTemplate jdbc, UUID benchmarkRunId) {
        jdbc.update("""
                UPDATE benchmark_runs b
                SET status=CASE WHEN EXISTS (SELECT 1 FROM benchmark_run_cases c
                    WHERE c.benchmark_run_id=b.id AND c.status<>'CANCELLED')
                    THEN 'COMPLETED' ELSE 'CANCELLED' END,
                    finished_at=clock_timestamp(), resource_version=resource_version+1
                WHERE b.id=? AND b.status='RUNNING' AND NOT EXISTS (
                    SELECT 1 FROM benchmark_run_cases c WHERE c.benchmark_run_id=b.id AND c.status IN
                        ('PENDING','PREPARING','RUNNING','ASSISTANCE_REQUIRED','EVIDENCE_PENDING','EVIDENCE_COLLECTING','JUDGING')
                )
                """, benchmarkRunId);
    }

    private static boolean matchesWork(Claim claim, RunWork work) {
        return claim.candidateRunId().equals(work.runId()) && claim.owner().workerId().equals(work.workerId())
                && claim.owner().incarnationId().equals(work.incarnationId());
    }
}
