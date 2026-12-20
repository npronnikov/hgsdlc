package ru.hgd.sdlc.bootstrap;

import ru.hgd.sdlc.application.execution.service.WorkspaceCleanupLogViews;
import jakarta.persistence.EntityManager;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns;
import ru.hgd.sdlc.application.execution.port.in.GateReadMetadataChanges;
import ru.hgd.sdlc.application.execution.port.in.WorkerRunProcessState;
import ru.hgd.sdlc.application.execution.port.in.WorkerQueuedRunCounts;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.WorkerRunProcessStateService;
import ru.hgd.sdlc.application.execution.service.BenchmarkSourceRunsService;
import ru.hgd.sdlc.application.execution.service.WorkerOwnerAdmissionService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.persistence.execution.ArtifactVersionJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.ArtifactVersionRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.NodeExecutionJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.NodeExecutionRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.AuditEventJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.AuditEventRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.DebugContinuationJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.DebugContinuationRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.FailureSnapshotOperationJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.FailureSnapshotRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.GateChatStoreImpl;
import ru.hgd.sdlc.adapters.persistence.execution.GateInstanceJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.GateInstanceRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.GateReviewCommentRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.GateReviewCycleRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.GateReviewSlotRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.OwnedRunCreationRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.RunJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.RunRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.RunRepositoryJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.RunRepositoryRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.RunScheduleJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.RunScheduleRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.RunWorkerQueueRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.RunWorkspaceCleanupLogJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.RunWorkspaceCleanupLogRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.WorkspaceCleanupQueueImpl;
import ru.hgd.sdlc.adapters.persistence.execution.events.GateReadMetadataChangesImpl;
import ru.hgd.sdlc.adapters.persistence.idempotency.IdempotencyJpaRepository;
import ru.hgd.sdlc.adapters.persistence.idempotency.IdempotencyRepositoryImpl;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;


@Configuration(proxyBeanMethods = false)
@Import({WorkerRegistryRepositoryImpl.class, WorkerOwnerAdmissionService.class, RunWorkerQueueRepositoryImpl.class, OwnedRunCreationRepositoryImpl.class,
        GateReviewCommentRepositoryImpl.class, GateReviewCycleRepositoryImpl.class, GateReviewSlotRepositoryImpl.class,
        WorkspaceCleanupQueueImpl.class, GateChatStoreImpl.class})
public class OrchestrationPersistenceConfiguration {
    @Bean
    GateReadMetadataChanges gateReadMetadataChanges(NamedParameterJdbcTemplate jdbc, RunChangeRecorder changes) {
        return new GateReadMetadataChangesImpl(jdbc, changes);
    }

    @Bean
    public BenchmarkSourceRuns benchmarkSourceRuns(ExecutionRunRepository runs, RunRepositoryRepository repositories) {
        return new BenchmarkSourceRunsService(runs, repositories);
    }

    @Bean
    public WorkerRunProcessState workerRunProcessState(ExecutionRunRepository runs) {
        return new WorkerRunProcessStateService(runs);
    }

    @Bean
    public WorkerQueuedRunCounts workerQueuedRunCounts(RunWorkerQueueRepository queue) {
        return queue::countReadyByWorker;
    }

    @Bean
    public IdempotencyRepository idempotencyRepository(IdempotencyJpaRepository idempotencyRepository, JdbcTemplate jdbc) {
        return new IdempotencyRepositoryImpl(idempotencyRepository, jdbc);
    }

    @Bean
    public ExecutionNodeExecutionRepository executionNodeExecutionRepository(
            NodeExecutionJpaRepository nodeExecutionRepository, RunChangeRecorder changes
    ) {
        return new NodeExecutionRepositoryImpl(nodeExecutionRepository, changes);
    }

    @Bean
    public ExecutionArtifactVersionRepository executionArtifactVersionRepository(
            ArtifactVersionJpaRepository artifactVersionRepository
    ) {
        return new ArtifactVersionRepositoryImpl(artifactVersionRepository);
    }

    @Bean
    public ExecutionAuditEventRepository executionAuditEventRepository(AuditEventJpaRepository auditEventRepository) {
        return new AuditEventRepositoryImpl(auditEventRepository);
    }

    @Bean
    public ExecutionRunRepository executionRunRepository(RunJpaRepository runRepository, EntityManager entityManager,
            RunChangeRecorder changes) {
        return new RunRepositoryImpl(runRepository, entityManager, changes);
    }

    @Bean
    public DebugContinuationRepository debugContinuationRepository(DebugContinuationJpaRepository repository) {
        return new DebugContinuationRepositoryImpl(repository);
    }

    @Bean
    public FailureSnapshotRepository failureSnapshotRepository(FailureSnapshotOperationJpaRepository repository,
            PlatformTransactionManager transactionManager) {
        return new FailureSnapshotRepositoryImpl(repository, transactionManager);
    }

    @Bean
    public ExecutionRunScheduleRepository executionRunScheduleRepository(
            RunScheduleJpaRepository runScheduleRepository
    ) {
        return new RunScheduleRepositoryImpl(runScheduleRepository);
    }

    @Bean
    public ExecutionGateInstanceRepository executionGateInstanceRepository(
            GateInstanceJpaRepository gateInstanceRepository
    ) {
        return new GateInstanceRepositoryImpl(gateInstanceRepository);
    }





    @Bean
    public WorkspaceCleanupLogViews workspaceCleanupLogViews(RunWorkspaceCleanupLogRepository logs) {
        return new WorkspaceCleanupLogViews(logs);
    }

    @Bean
    public RunWorkspaceCleanupLogRepository runWorkspaceCleanupLogRepository(
            RunWorkspaceCleanupLogJpaRepository runWorkspaceCleanupLogRepository, NamedParameterJdbcTemplate jdbc
    ) {
        return new RunWorkspaceCleanupLogRepositoryImpl(runWorkspaceCleanupLogRepository, jdbc);
    }

    @Bean
    public RunRepositoryRepository runRepositoryRepository(RunRepositoryJpaRepository runRepository, RunChangeRecorder changes) {
        return new RunRepositoryRepositoryImpl(runRepository, changes);
    }
}
