package ru.hgd.sdlc.adapters.persistence.execution;

import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.RunListCounts;
import ru.hgd.sdlc.application.execution.result.RunListFilter;
import ru.hgd.sdlc.application.execution.port.out.RunCleanupCandidate;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunStartFailure;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class RunRepositoryImpl implements ExecutionRunRepository {
    private final RunJpaRepository repository;
    private final EntityManager entityManager;
    private final RunChangeRecorder changes;

    public RunRepositoryImpl(RunJpaRepository repository, EntityManager entityManager, RunChangeRecorder changes) {
        this.repository = repository;
        this.entityManager = entityManager;
        this.changes = changes;
    }
    @Override
    public Optional<RunEntity> findById(UUID id) {
        return repository.findById(id);
    }

    @Override
    public List<RunEntity> findAllById(Collection<UUID> ids) {
        return ids == null || ids.isEmpty() ? List.of() : repository.findAllById(ids);
    }
    @Override
    public Optional<RunEntity> findByIdAndProjectTeamId(UUID id, UUID teamId) {
        return repository.findByIdAndProjectTeamId(id, teamId);
    }
    @Override
    public RunEntity save(RunEntity run) {
        return repository.save(run);
    }
    @Override
    public int recordAcpProcess(UUID runId, AcpProcessStatus status, Long pid, Instant startedAt, Instant lastSeenAt,
            String command) {
        return recordAcpChange(runId, repository.recordAcpProcess(runId, status, pid, startedAt, lastSeenAt, command));
    }

    @Override
    public int clearAcpProcess(UUID runId, AcpProcessStatus status, Instant lastSeenAt) {
        return recordAcpChange(runId, repository.clearAcpProcess(runId, status, lastSeenAt));
    }

    @Override
    public void recordOwnedTokenUsage(UUID runId, String tokenUsageJson) {
        if (repository.recordOwnedTokenUsage(runId, tokenUsageJson) == 1) {
            changes.record(runId, RunChangeKind.RUN_CHANGED);
        }
    }

    // A replay of unchanged ACP state still succeeds if Run admission accepted the operation.
    private int recordAcpChange(UUID runId, int updated) {
        if (updated == 1) {
            changes.record(runId, RunChangeKind.RUN_CHANGED);
            return 1;
        }
        return repository.existsById(runId) ? 1 : 0;
    }

    @Override
    public Optional<RunEntity> findByIdForUpdate(UUID id) {
        return repository.findByIdForUpdate(id);
    }
    @Override
    public Optional<UUID> findScheduleId(UUID id) {
        return repository.findScheduleId(id);
    }
    @Override
    public List<RunEntity> saveAll(List<RunEntity> runs) {
        return repository.saveAll(runs);
    }
    @Override
    public void flush() {
        repository.flush();
    }
    @Override
    public List<RunCleanupCandidate> findAllCleanupCandidates() {
        return repository.findAllCleanupCandidates();
    }
    @Override
    public Optional<RunStatus> findStatusById(UUID id) {
        return repository.findStatusById(id);
    }
    @Override
    public boolean markCleared(UUID id, Instant clearedAt) {
        // Graph gate mutations use a gate guard. AI clarification and cleanup both serialize on the Run row.
        entityManager.createQuery("""
                select g from GateInstanceEntity g where g.runId = :runId and g.closedAt is null
                  and g.gateKind <> ru.hgd.sdlc.domain.execution.GateKind.AI_CLARIFICATION
                order by g.openedAt desc
                """,
                        ru.hgd.sdlc.domain.execution.GateInstanceEntity.class)
                .setParameter("runId", id).setMaxResults(1)
                .setLockMode(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE).getResultList();
        boolean cleared = repository.markCleared(id, clearedAt) == 1;
        if (cleared) {
            changes.record(id, RunChangeKind.RUN_CHANGED);
        }
        return cleared;
    }
    @Override
    public List<RunEntity> findAllByOrderByCreatedAtDesc(Pageable pageable) {
        return repository.findAllByOrderByCreatedAtDesc(pageable);
    }

    @Override
    public List<RunEntity> findByProjectTeamIdOrderByCreatedAtDesc(UUID teamId) {
        return repository.findByProjectTeamIdOrderByCreatedAtDesc(teamId);
    }

    @Override
    public List<RunEntity> findByProjectTeamIdOrderByCreatedAtDesc(UUID teamId, Pageable pageable) {
        return repository.findByProjectTeamIdOrderByCreatedAtDesc(teamId, pageable);
    }
    @Override
    public long countByStatusIn(Collection<RunStatus> statuses) {
        return repository.countByStatusIn(statuses);
    }

    @Override
    public long countByStatusInAndProjectTeamId(Collection<RunStatus> statuses, UUID teamId) {
        return repository.countByStatusInAndProjectTeamId(statuses, teamId);
    }

    @Override
    public long countByStatusInAndCreatedAtGreaterThanEqual(Collection<RunStatus> statuses, Instant createdAt) {
        return repository.countByStatusInAndCreatedAtGreaterThanEqual(statuses, createdAt);
    }

    @Override
    public long countByStatusInAndCreatedAtGreaterThanEqualAndProjectTeamId(
            Collection<RunStatus> statuses,
            Instant createdAt,
            UUID teamId
    ) {
        return repository.countByStatusInAndCreatedAtGreaterThanEqualAndProjectTeamId(statuses, createdAt, teamId);
    }
    @Override
    public boolean existsByProjectIdAndTargetBranchAndStatusIn(
            UUID projectId,
            String targetBranch,
            Collection<RunStatus> statuses
    ) {
        return repository.existsByProjectIdAndTargetBranchAndStatusIn(projectId, targetBranch, statuses);
    }
    @Override
    public Optional<BlockingRun> findLatestActiveNonBenchmarkNonDebugRunByProjectBranchAndStatuses(
            UUID projectId,
            String targetBranch,
            Collection<RunStatus> statuses
    ) {
        return repository.findActiveNonBenchmarkNonDebugRunsByProjectBranchAndStatuses(
                projectId,
                targetBranch,
                statuses,
                PageRequest.of(0, 1)
        ).stream()
                .findFirst()
                .map(run -> new BlockingRun(run.getId(), run.getStatus(), run.getTargetBranch()));
    }

    @Override
    public List<RunEntity> findByCreatedAtBeforeOrderByCreatedAtAsc(Instant createdAt) {
        return repository.findByCreatedAtBeforeOrderByCreatedAtAsc(createdAt);
    }
    @Override
    public List<RetentionCandidate> findRetentionCandidates(Instant cutoff, RetentionCandidate after, int limit) {
        return repository.findRetentionCandidates(cutoff, RunStartFailure.nonRecoverableCodes(), after != null,
                after == null ? cutoff : after.lastActivity(), after == null ? new UUID(0, 0) : after.id(), limit)
                .stream().map(row -> new RetentionCandidate(UUID.fromString(row.getRunId()), retentionInstant(row.getLastActivity()))).toList();
    }

    @Override
    public Instant findLastActivity(UUID runId) {
        return retentionInstant(repository.findLastActivity(runId));
    }

    // Hibernate exposes native TIMESTAMP WITH TIME ZONE as Instant in PostgreSQL and OffsetDateTime in H2.
    private static Instant retentionInstant(Object activity) {
        return activity instanceof OffsetDateTime time ? time.toInstant() : (Instant) activity;
    }

    @Override
    public List<RunEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId) {
        return repository.findByProjectIdOrderByCreatedAtDesc(projectId);
    }

    @Override
    public List<RunEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId, Pageable pageable) {
        return repository.findByProjectIdOrderByCreatedAtDesc(projectId, pageable);
    }

    @Override
    public List<RunEntity> findByProjectIdAndProjectTeamIdOrderByCreatedAtDesc(UUID projectId, UUID teamId) {
        return repository.findByProjectIdAndProjectTeamIdOrderByCreatedAtDesc(projectId, teamId);
    }

    @Override
    public List<RunEntity> findByProjectIdAndProjectTeamIdOrderByCreatedAtDesc(UUID projectId, UUID teamId, Pageable pageable) {
        return repository.findByProjectIdAndProjectTeamIdOrderByCreatedAtDesc(projectId, teamId, pageable);
    }

    @Override
    public List<RunEntity> findCompletedProductionByProjectIdAndFinishedAtBetween(
            UUID projectId,
            Instant finishedFromInclusive,
            Instant finishedToExclusive
    ) {
        return repository.findCompletedProductionByProjectIdAndFinishedAtBetween(
                projectId,
                finishedFromInclusive,
                finishedToExclusive
        );
    }

    @Override
    public List<RunEntity> findByFlowCanonicalNameAndDebugModeOrderByCreatedAtDesc(
            String flowCanonicalName,
            boolean debugMode,
            Pageable pageable
    ) {
        return repository.findByFlowCanonicalNameAndDebugModeOrderByCreatedAtDesc(flowCanonicalName, debugMode, pageable);
    }

    @Override
    public List<RunEntity> findByFlowCanonicalNameAndDebugModeAndProjectTeamIdOrderByCreatedAtDesc(
            String flowCanonicalName,
            boolean debugMode,
            UUID teamId,
            Pageable pageable
    ) {
        return repository.findByFlowCanonicalNameAndDebugModeAndProjectTeamIdOrderByCreatedAtDesc(
                flowCanonicalName,
                debugMode,
                teamId,
                pageable
        );
    }

    @Override
    public boolean existsActiveByScheduleIdAndStatuses(UUID scheduleId, Collection<RunStatus> statuses) {
        return repository.existsActiveByScheduleIdAndStatuses(scheduleId, statuses);
    }

    @Override
    public Optional<RunEntity> findFirstByScheduleIdOrderByCreatedAtDesc(UUID scheduleId) {
        return repository.findFirstByScheduleIdOrderByCreatedAtDesc(scheduleId);
    }

    @Override
    public void deleteByIdIn(Collection<UUID> runIds) {
        for (UUID runId : runIds.stream().distinct().sorted().toList()) {
            repository.findByIdForUpdate(runId).ifPresent(run -> changes.removed(runId, run.getProjectId()));
        }
        repository.deleteByIdIn(runIds);
    }

    @Override
    public List<RunEntity> findRuns(RunListFilter filter, int page, int size) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<RunEntity> query = cb.createQuery(RunEntity.class);
        Root<RunEntity> root = query.from(RunEntity.class);
        query.select(root)
                .where(runFilterPredicates(root, query, cb, filter))
                .orderBy(cb.desc(root.get("createdAt")), cb.desc(root.get("id")));
        return entityManager.createQuery(query)
                .setFirstResult(Math.max(page, 0) * Math.max(size, 1))
                .setMaxResults(Math.max(size, 1))
                .getResultList();
    }

    @Override
    public RunListCounts countRuns(RunListFilter filter) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Long> countQuery = cb.createQuery(Long.class);
        Root<RunEntity> countRoot = countQuery.from(RunEntity.class);
        countQuery.select(cb.count(countRoot)).where(runFilterPredicates(countRoot, countQuery, cb, filter));
        long total = entityManager.createQuery(countQuery).getSingleResult();

        CriteriaQuery<Object[]> statusQuery = cb.createQuery(Object[].class);
        Root<RunEntity> statusRoot = statusQuery.from(RunEntity.class);
        statusQuery.multiselect(statusRoot.get("status"), cb.count(statusRoot))
                .where(runFilterPredicates(statusRoot, statusQuery, cb, filter))
                .groupBy(statusRoot.get("status"));
        Map<RunStatus, Long> byStatus = new LinkedHashMap<>();
        for (Object[] row : entityManager.createQuery(statusQuery).getResultList()) {
            byStatus.put((RunStatus) row[0], (Long) row[1]);
        }
        return new RunListCounts(total, byStatus);
    }

    @Override
    public List<String> findDistinctRunCreators(UUID teamId, Boolean debugMode) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<String> query = cb.createQuery(String.class);
        Root<RunEntity> root = query.from(RunEntity.class);
        query.select(root.get("createdBy")).distinct(true);
        List<Predicate> predicates = new ArrayList<>();
        if (teamId != null) {
            predicates.add(projectTeamExists(root, query, cb, teamId, null));
        }
        if (debugMode != null) {
            predicates.add(cb.equal(root.get("debugMode"), debugMode));
        }
        query.where(predicates.toArray(new Predicate[0])).orderBy(cb.asc(root.get("createdBy")));
        return entityManager.createQuery(query).getResultList();
    }

    private Predicate[] runFilterPredicates(Root<RunEntity> root, CriteriaQuery<?> query, CriteriaBuilder cb, RunListFilter filter) {
        List<Predicate> predicates = new ArrayList<>();
        if (filter.teamId() != null) {
            predicates.add(projectTeamExists(root, query, cb, filter.teamId(), null));
        }
        if (filter.projectId() != null) {
            predicates.add(cb.equal(root.get("projectId"), filter.projectId()));
        }
        if (filter.beforeCreatedAt() != null) {
            var createdAt = root.<Instant>get("createdAt");
            predicates.add(cb.or(cb.lessThan(createdAt, filter.beforeCreatedAt()),
                    cb.and(cb.equal(createdAt, filter.beforeCreatedAt()),
                            cb.lessThan(root.<UUID>get("id"), filter.beforeId()))));
        }
        if (filter.createdBy() != null) {
            predicates.add(cb.equal(root.get("createdBy"), filter.createdBy()));
        }
        if (filter.statuses() != null && !filter.statuses().isEmpty()) {
            predicates.add(root.get("status").in(filter.statuses()));
        }
        if (filter.debugMode() != null) {
            predicates.add(cb.equal(root.get("debugMode"), filter.debugMode()));
        }
        if (filter.searchText() != null && !filter.searchText().isBlank()) {
            predicates.add(searchPredicate(root, query, cb, filter.searchText().trim()));
        }
        return predicates.toArray(new Predicate[0]);
    }

    private Predicate searchPredicate(Root<RunEntity> root, CriteriaQuery<?> query, CriteriaBuilder cb, String raw) {
        String pattern = "%" + raw.toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_") + "%";
        List<Predicate> alternatives = new ArrayList<>();
        for (String field : List.of("flowCanonicalName", "targetBranch", "workBranch", "currentNodeId", "createdBy")) {
            alternatives.add(cb.like(cb.lower(root.get(field)), pattern, '\\'));
        }
        for (String enumField : List.of("status", "publishStatus")) {
            alternatives.add(cb.like(cb.lower(root.get(enumField).as(String.class)), pattern, '\\'));
        }
        try {
            alternatives.add(cb.equal(root.get("id"), UUID.fromString(raw)));
        } catch (IllegalArgumentException ignored) {
            // не UUID — просто не участвует в поиске
        }
        alternatives.add(projectTeamExists(root, query, cb, null, pattern));
        return cb.or(alternatives.toArray(new Predicate[0]));
    }

    // teamId != null → «ран виден команде»; namePattern != null → матчинг имени проекта для поиска
    private Predicate projectTeamExists(
            Root<RunEntity> root,
            CriteriaQuery<?> query,
            CriteriaBuilder cb,
            UUID teamId,
            String namePattern
    ) {
        var sub = query.subquery(Long.class);
        // Shared-database read projection references the owned Projects entity by its stable JPA name.
        var projectType = entityManager.getMetamodel().getEntities().stream()
                .filter(entity -> entity.getName().equals("Project")).findFirst().orElseThrow();
        Root<?> project = sub.from(projectType);
        List<Predicate> conditions = new ArrayList<>();
        conditions.add(cb.equal(project.get("id"), root.get("projectId")));
        if (teamId != null) {
            conditions.add(cb.equal(project.get("teamId"), teamId));
        }
        if (namePattern != null) {
            conditions.add(cb.like(cb.lower(project.get("name")), namePattern, '\\'));
        }
        sub.select(cb.literal(1L)).where(conditions.toArray(new Predicate[0]));
        return cb.exists(sub);
    }
}
