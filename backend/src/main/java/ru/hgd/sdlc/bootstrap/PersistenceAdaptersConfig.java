package ru.hgd.sdlc.bootstrap;

import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.jdbc.JdbcConnectionDetails;
import org.springframework.boot.jdbc.DatabaseDriver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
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
import ru.hgd.sdlc.adapters.persistence.catalog.skill.SkillFileJpaRepository;
import ru.hgd.sdlc.adapters.persistence.catalog.skill.SkillJpaRepository;
import ru.hgd.sdlc.adapters.persistence.catalog.skill.SkillRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.catalog.skill.TagJpaRepository;
import ru.hgd.sdlc.adapters.persistence.catalog.subagent.SubagentJpaRepository;
import ru.hgd.sdlc.adapters.persistence.catalog.subagent.SubagentRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.*;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantChatMessageJpaRepository;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantChatMessageRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantConversationJpaRepository;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantConversationRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantProposalJpaRepository;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantProposalRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.assistant.GateConversationLinkJpaRepository;
import ru.hgd.sdlc.adapters.persistence.idempotency.IdempotencyJpaRepository;
import ru.hgd.sdlc.adapters.persistence.idempotency.IdempotencyRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.project.ProjectJpaRepository;
import ru.hgd.sdlc.adapters.persistence.project.ProjectRepositoryRefJpaRepository;
import ru.hgd.sdlc.adapters.persistence.project.ProjectRepositoryRefRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.project.ProjectRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.project.ProjectPublicationTemplatesJpaRepository;
import ru.hgd.sdlc.adapters.persistence.project.ProjectPublicationTemplatesRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.publication.PublicationApprovalJpaRepository;
import ru.hgd.sdlc.adapters.persistence.publication.PublicationJobJpaRepository;
import ru.hgd.sdlc.adapters.persistence.publication.PublicationRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.publication.PublicationRequestJpaRepository;
import ru.hgd.sdlc.adapters.persistence.settings.SettingsJpaRepository;
import ru.hgd.sdlc.adapters.persistence.settings.SettingsRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.settings.ScmProviderConfigJpaRepository;
import ru.hgd.sdlc.adapters.persistence.settings.ScmProviderConfigRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.serverstate.ServerMetricSampleJpaRepository;
import ru.hgd.sdlc.adapters.persistence.serverstate.ServerMetricSampleRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.settings.mcp.McpServerSettingsJpaRepository;
import ru.hgd.sdlc.adapters.persistence.settings.mcp.McpServerSettingsRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.team.TeamJpaRepository;
import ru.hgd.sdlc.adapters.persistence.team.TeamRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.catalog.workflow.WorkflowJpaRepository;
import ru.hgd.sdlc.adapters.persistence.catalog.workflow.WorkflowRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.webhook.*;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCommentRepository;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.application.auth.port.out.AuthBootstrapStateRepository;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.application.auth.port.out.IdentityLinkRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.execution.*;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantProposalRepository;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectPublicationTemplatesRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.useractivity.service.JournalingExecutionAuditEventRepository;
import ru.hgd.sdlc.application.useractivity.service.RunAuditJournalBridge;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;

@Configuration
public class PersistenceAdaptersConfig {
    @Bean
    public CatalogTextLength catalogTextLength(JdbcConnectionDetails connectionDetails) {
        return DatabaseDriver.fromJdbcUrl(connectionDetails.getJdbcUrl()) == DatabaseDriver.H2
                ? CatalogTextLength.UTF16_UNITS : CatalogTextLength.CODE_POINTS;
    }

    @Bean
    public SettingsRepository settingsRepository(SettingsJpaRepository settingsRepository) {
        return new SettingsRepositoryImpl(settingsRepository);
    }

    @Bean
    public McpServerSettingsRepository mcpServerSettingsRepository(
            McpServerSettingsJpaRepository mcpServerSettingsRepository
    ) {
        return new McpServerSettingsRepositoryImpl(mcpServerSettingsRepository);
    }

    @Bean
    public ScmProviderConfigRepository scmProviderConfigRepository(
            ScmProviderConfigJpaRepository scmProviderConfigRepository
    ) {
        return new ScmProviderConfigRepositoryImpl(scmProviderConfigRepository);
    }

    @Bean
    public PublicationRepository publicationRepository(
            PublicationRequestJpaRepository publicationRequestRepository,
            PublicationApprovalJpaRepository publicationApprovalRepository,
            PublicationJobJpaRepository publicationJobRepository
    ) {
        return new PublicationRepositoryImpl(
                publicationRequestRepository,
                publicationApprovalRepository,
                publicationJobRepository
        );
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
    public AuthBootstrapStateRepository authBootstrapStateRepository(
            AuthBootstrapStateJpaRepository repository
    ) {
        return new AuthBootstrapStateRepositoryImpl(repository);
    }

    @Bean
    public SkillRepository skillRepository(
            SkillJpaRepository skillRepository,
            SkillFileJpaRepository skillFileRepository,
            TagJpaRepository tagRepository
    ) {
        return new SkillRepositoryImpl(skillRepository, skillFileRepository, tagRepository);
    }

    @Bean
    public SubagentRepository subagentRepository(
            SubagentJpaRepository subagentRepository,
            TagJpaRepository tagRepository
    ) {
        return new SubagentRepositoryImpl(subagentRepository, tagRepository);
    }

    @Bean
    public IdempotencyRepository idempotencyRepository(IdempotencyJpaRepository idempotencyRepository) {
        return new IdempotencyRepositoryImpl(idempotencyRepository);
    }

    @Bean
    public ProjectRepository projectRepository(ProjectJpaRepository projectRepository) {
        return new ProjectRepositoryImpl(projectRepository);
    }

    @Bean
    public ProjectPublicationTemplatesRepository projectPublicationTemplatesRepository(
            ProjectPublicationTemplatesJpaRepository repository
    ) {
        return new ProjectPublicationTemplatesRepositoryImpl(repository);
    }

    @Bean
    public ProjectRepositoryRefRepository projectRepositoryRefRepository(
            ProjectRepositoryRefJpaRepository projectRepository
    ) {
        return new ProjectRepositoryRefRepositoryImpl(projectRepository);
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

    @Bean
    public RunWorkspaceCleanupLogRepository runWorkspaceCleanupLogRepository(
            RunWorkspaceCleanupLogJpaRepository runWorkspaceCleanupLogRepository
    ) {
        return new RunWorkspaceCleanupLogRepositoryImpl(runWorkspaceCleanupLogRepository);
    }

    @Bean
    public ServerMetricSampleRepository serverMetricSampleRepository(
            ServerMetricSampleJpaRepository serverMetricSampleRepository
    ) {
        return new ServerMetricSampleRepositoryImpl(serverMetricSampleRepository);
    }

    @Bean
    public AssistantConversationRepository assistantConversationRepository(
            AssistantConversationJpaRepository assistantConversationRepository,
            GateConversationLinkJpaRepository gateConversationLinkRepository
    ) {
        return new AssistantConversationRepositoryImpl(assistantConversationRepository, gateConversationLinkRepository);
    }

    @Bean
    public AssistantChatMessageRepository assistantChatMessageRepository(
            AssistantChatMessageJpaRepository assistantChatMessageRepository
    ) {
        return new AssistantChatMessageRepositoryImpl(assistantChatMessageRepository);
    }

    @Bean
    public AssistantProposalRepository assistantProposalRepository(
            AssistantProposalJpaRepository assistantProposalJpaRepository
    ) {
        return new AssistantProposalRepositoryImpl(assistantProposalJpaRepository);
    }

    @Bean
    public ExecutionArtifactVersionRepository executionArtifactVersionRepository(
            ArtifactVersionJpaRepository artifactVersionRepository
    ) {
        return new ArtifactVersionRepositoryImpl(artifactVersionRepository);
    }

    @Bean
    public ExecutionRunRepository executionRunRepository(RunJpaRepository runRepository, EntityManager entityManager) {
        return new RunRepositoryImpl(runRepository, entityManager);
    }

    @Bean
    public RunRepositoryRepository runRepositoryRepository(RunRepositoryJpaRepository runRepository) {
        return new RunRepositoryRepositoryImpl(runRepository);
    }

    @Bean
    public FailureSnapshotRepository failureSnapshotRepository(
            FailureSnapshotOperationJpaRepository repository,
            PlatformTransactionManager transactionManager
    ) {
        return new FailureSnapshotRepositoryImpl(repository, transactionManager);
    }

    @Bean
    public ExecutionRunScheduleRepository executionRunScheduleRepository(
            RunScheduleJpaRepository runScheduleRepository
    ) {
        return new RunScheduleRepositoryImpl(runScheduleRepository);
    }

    @Bean
    public GateReviewCycleRepository gateReviewCycleRepository(
            GateReviewCycleJpaRepository repository
    ) {
        return new GateReviewCycleRepositoryImpl(repository);
    }

    @Bean
    public GateReviewSlotRepository gateReviewSlotRepository(
            GateReviewSlotJpaRepository repository
    ) {
        return new GateReviewSlotRepositoryImpl(repository);
    }

    @Bean
    public GateReviewCommentRepository gateReviewCommentRepository(
            GateReviewCommentJpaRepository repository,
            ru.hgd.sdlc.adapters.persistence.execution.GateReviewReplyJpaRepository replies
    ) {
        return new GateReviewCommentRepositoryImpl(repository, replies);
    }

    @Bean
    public ExecutionGateInstanceRepository executionGateInstanceRepository(
            GateInstanceJpaRepository gateInstanceRepository
    ) {
        return new GateInstanceRepositoryImpl(gateInstanceRepository);
    }

    @Bean
    public WorkflowRepository workflowRepository(WorkflowJpaRepository workflowRepository) {
        return new WorkflowRepositoryImpl(workflowRepository);
    }

    @Bean
    public ApiKeyRepository apiKeyRepository(ApiKeyJpaRepository apiKeyJpaRepository) {
        return new ApiKeyRepositoryImpl(apiKeyJpaRepository);
    }

    @Bean
    public WebhookRepository webhookRepository(
            OutboundHookJpaRepository outboundHooks,
            RunOutboundHookJpaRepository runOutboundHooks,
            OutboundHookRecordJpaRepository outboundRecords
    ) {
        return new WebhookRepositoryImpl(outboundHooks, runOutboundHooks, outboundRecords);
    }

    @Bean
    public ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository userActivityRepository(
            ru.hgd.sdlc.adapters.persistence.useractivity.UserActivityJpaRepository userActivityJpaRepository
    ) {
        return new ru.hgd.sdlc.adapters.persistence.useractivity.UserActivityRepositoryImpl(userActivityJpaRepository);
    }
}
