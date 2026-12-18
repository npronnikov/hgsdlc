package ru.hgd.sdlc.bootstrap;

import jakarta.persistence.EntityManager;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import ru.hgd.sdlc.bootstrap.identity.IdentityPersistenceConfiguration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.execution.ArtifactVersionJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.CatalogOperationLeaseStoreImpl;
import ru.hgd.sdlc.adapters.persistence.execution.ArtifactVersionRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.NodeExecutionJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.NodeExecutionRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.AuditEventJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.AuditEventRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.DebugContinuationJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.DebugContinuationRepositoryImpl;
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
import ru.hgd.sdlc.adapters.persistence.idempotency.IdempotencyJpaRepository;
import ru.hgd.sdlc.adapters.persistence.idempotency.IdempotencyRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.project.ProjectJpaRepository;
import ru.hgd.sdlc.adapters.persistence.project.ProjectRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.settings.ScmProviderConfigJpaRepository;
import ru.hgd.sdlc.adapters.persistence.settings.ScmProviderConfigRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.settings.SettingsJpaRepository;
import ru.hgd.sdlc.adapters.persistence.settings.SettingsRepositoryImpl;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

@Configuration(proxyBeanMethods = false)
@EntityScan(basePackages = {"ru.hgd.sdlc.domain", "ru.hgd.sdlc.adapters.persistence.auth",
        "ru.hgd.sdlc.adapters.persistence.team"})
@EnableJpaRepositories(basePackages = "ru.hgd.sdlc.adapters.persistence")
@Import({IdentityPersistenceConfiguration.class, AssistantPersistenceConfiguration.class, WorkerSchemaRuntimeConfiguration.class, ServerMetricPersistenceConfiguration.class,
        WorkerRegistryRepositoryImpl.class, RunEventPublicationConfiguration.class,
        RunWorkerQueueRepositoryImpl.class, OwnedRunCreationRepositoryImpl.class,
        GateReviewCommentRepositoryImpl.class, GateReviewCycleRepositoryImpl.class, GateReviewSlotRepositoryImpl.class})
public class CorePersistenceConfiguration {
    @Bean
    public CatalogOperationLeaseStore catalogOperationLeaseStore(JdbcTemplate jdbc) {
        return new CatalogOperationLeaseStoreImpl(jdbc);
    }

    @Bean
    public IdempotencyRepository idempotencyRepository(IdempotencyJpaRepository idempotencyRepository, JdbcTemplate jdbc) {
        return new IdempotencyRepositoryImpl(idempotencyRepository, jdbc);
    }

    @Bean
    public ProjectRepository projectRepository(ProjectJpaRepository projectRepository) {
        return new ProjectRepositoryImpl(projectRepository);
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
    public ScmProviderConfigRepository scmProviderConfigRepository(
            ScmProviderConfigJpaRepository scmProviderConfigRepository
    ) {
        return new ScmProviderConfigRepositoryImpl(scmProviderConfigRepository);
    }

    @Bean
    public SettingsRepository settingsRepository(SettingsJpaRepository settingsRepository) {
        return new SettingsRepositoryImpl(settingsRepository);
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
