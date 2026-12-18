package ru.hgd.sdlc.bootstrap;

import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.auth.ApiKeyJpaRepository;
import ru.hgd.sdlc.adapters.persistence.auth.ApiKeyRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.auth.AuthBootstrapStateJpaRepository;
import ru.hgd.sdlc.adapters.persistence.auth.AuthBootstrapStateRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.auth.AuthSessionJpaRepository;
import ru.hgd.sdlc.adapters.persistence.auth.AuthSessionRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.auth.IdentityLinkJpaRepository;
import ru.hgd.sdlc.adapters.persistence.auth.IdentityLinkRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.auth.UserJpaRepository;
import ru.hgd.sdlc.adapters.persistence.auth.UserRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.ArtifactVersionJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.ArtifactVersionRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.NodeExecutionJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.NodeExecutionRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.AuditEventJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.AuditEventRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityChain;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityJobLease;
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
import ru.hgd.sdlc.adapters.persistence.team.TeamJpaRepository;
import ru.hgd.sdlc.adapters.persistence.team.TeamRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.useractivity.UserActivityJpaRepository;
import ru.hgd.sdlc.adapters.persistence.useractivity.UserActivityRepositoryImpl;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.application.auth.port.out.AuthBootstrapStateRepository;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.application.auth.port.out.IdentityLinkRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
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
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityJobLease;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.service.JournalingExecutionAuditEventRepository;
import ru.hgd.sdlc.application.useractivity.service.RunAuditJournalBridge;

@Configuration(proxyBeanMethods = false)
@EntityScan(basePackages = "ru.hgd.sdlc.domain")
@EnableJpaRepositories(basePackages = "ru.hgd.sdlc.adapters.persistence")
@Import({AssistantPersistenceConfiguration.class, WorkerSchemaRuntimeConfiguration.class, ServerMetricPersistenceConfiguration.class,
        WorkerRegistryRepositoryImpl.class,
        RunWorkerQueueRepositoryImpl.class, OwnedRunCreationRepositoryImpl.class,
        GateReviewCommentRepositoryImpl.class, GateReviewCycleRepositoryImpl.class, GateReviewSlotRepositoryImpl.class})
public class CorePersistenceConfiguration {
    @Bean
    public IdempotencyRepository idempotencyRepository(IdempotencyJpaRepository idempotencyRepository, JdbcTemplate jdbc) {
        return new IdempotencyRepositoryImpl(idempotencyRepository, jdbc);
    }

    @Bean
    public AuthSessionRepository authSessionRepository(AuthSessionJpaRepository authSessionRepository) {
        return new AuthSessionRepositoryImpl(authSessionRepository);
    }

    @Bean
    public UserRepository userRepository(UserJpaRepository userRepository) {
        return new UserRepositoryImpl(userRepository);
    }

    @Bean
    public IdentityLinkRepository identityLinkRepository(IdentityLinkJpaRepository identityLinkJpaRepository) {
        return new IdentityLinkRepositoryImpl(identityLinkJpaRepository);
    }

    @Bean
    public AuthBootstrapStateRepository authBootstrapStateRepository(AuthBootstrapStateJpaRepository repository) {
        return new AuthBootstrapStateRepositoryImpl(repository);
    }

    @Bean
    public ApiKeyRepository apiKeyRepository(ApiKeyJpaRepository apiKeyJpaRepository) {
        return new ApiKeyRepositoryImpl(apiKeyJpaRepository);
    }

    @Bean
    public ProjectRepository projectRepository(ProjectJpaRepository projectRepository) {
        return new ProjectRepositoryImpl(projectRepository);
    }

    @Bean
    public TeamRepository teamRepository(TeamJpaRepository teamRepository) {
        return new TeamRepositoryImpl(teamRepository);
    }

    @Bean
    public ExecutionNodeExecutionRepository executionNodeExecutionRepository(
            NodeExecutionJpaRepository nodeExecutionRepository
    ) {
        return new NodeExecutionRepositoryImpl(nodeExecutionRepository);
    }

    @Bean
    public ExecutionArtifactVersionRepository executionArtifactVersionRepository(
            ArtifactVersionJpaRepository artifactVersionRepository
    ) {
        return new ArtifactVersionRepositoryImpl(artifactVersionRepository);
    }

    @Bean
    public AuditEventRepositoryImpl auditEventRepository(AuditEventJpaRepository auditEventRepository) {
        return new AuditEventRepositoryImpl(auditEventRepository);
    }

    /**
     * Хранилище аудита запусков с мостом в журнал действий: системные события (жизненный цикл
     * запуска, гейты, агент, публикация) проходят через одну точку — {@code save}. Само
     * JPA-хранилище остаётся отдельным бином, чтобы не потерять его транзакционность.
     */
    @Bean
    @Primary
    public ExecutionAuditEventRepository executionAuditEventRepository(
            AuditEventRepositoryImpl auditEventRepository,
            ObjectProvider<RunAuditJournalBridge> runAuditJournalBridge
    ) {
        RunAuditJournalBridge bridge = runAuditJournalBridge.getIfAvailable();
        return bridge == null
                ? auditEventRepository
                : new JournalingExecutionAuditEventRepository(auditEventRepository, bridge);
    }

    /** Аренда фоновой работы журнала: очистка и проверка целостности идут на одном экземпляре за раз. */
    @Bean
    public UserActivityJobLease userActivityJobLease(JdbcTemplate jdbcTemplate,
                                                     ObjectProvider<AuditUserActivityProperties> auditProperties) {
        return new JdbcUserActivityJobLease(jdbcTemplate,
                auditProperties.getIfAvailable(AuditUserActivityProperties::new).getSourceNode());
    }

    @Bean
    public UserActivityRepository userActivityRepository(UserActivityJpaRepository userActivityJpaRepository,
                                                         ObjectProvider<JdbcUserActivityChain> chain) {
        return new UserActivityRepositoryImpl(userActivityJpaRepository, chain.getIfAvailable());
    }

    @Bean
    public ExecutionRunRepository executionRunRepository(RunJpaRepository runRepository, EntityManager entityManager) {
        return new RunRepositoryImpl(runRepository, entityManager);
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
    public RunRepositoryRepository runRepositoryRepository(RunRepositoryJpaRepository runRepository) {
        return new RunRepositoryRepositoryImpl(runRepository);
    }
}
