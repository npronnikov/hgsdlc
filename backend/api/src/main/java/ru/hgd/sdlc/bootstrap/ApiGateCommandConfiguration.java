package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.execution.OwnedGateInputRepositoryImpl;
import ru.hgd.sdlc.adapters.rest.runtime.AiClarificationController;
import ru.hgd.sdlc.adapters.rest.runtime.GateCommandController;
import ru.hgd.sdlc.adapters.rest.runtime.GateReviewController;
import ru.hgd.sdlc.adapters.rest.runtime.GateReviewRestMapper;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.GateCommandStateWriter;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.service.AiClarificationAccessPolicy;
import ru.hgd.sdlc.application.execution.service.AiClarificationGateService;
import ru.hgd.sdlc.application.execution.service.GateCommandStatusReader;
import ru.hgd.sdlc.application.execution.service.GateReadQueries;
import ru.hgd.sdlc.application.execution.service.GateReworkInstructionService;
import ru.hgd.sdlc.application.execution.service.GateReviewCommentResultAssembler;
import ru.hgd.sdlc.application.execution.service.GateReviewCommentService;
import ru.hgd.sdlc.application.execution.service.GateReviewQueryService;
import ru.hgd.sdlc.application.execution.service.GateReviewService;
import ru.hgd.sdlc.application.execution.service.GateReviewStateResultAssembler;
import ru.hgd.sdlc.application.execution.service.OwnedGateAdmission;
import ru.hgd.sdlc.application.execution.support.CurrentRunLineService;
import ru.hgd.sdlc.application.execution.support.GateCommitIdentityResolver;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateReviewCommentContextSnapshot;
import ru.hgd.sdlc.application.execution.support.GateReviewDiscussionSnapshot;
import ru.hgd.sdlc.application.execution.support.GateReviewInstructionBuilder;
import ru.hgd.sdlc.application.execution.support.GateReviewOutcomeTxService;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService;
import ru.hgd.sdlc.application.execution.support.GateReviewRoleCandidates;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.ReworkCheckpointReader;
import ru.hgd.sdlc.application.execution.support.ReviewDisplayNames;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.SettingsNormalizer;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.application.webhook.service.HookManagementService;
import ru.hgd.sdlc.domain.shared.ConflictException;


@Configuration(proxyBeanMethods = false)
@Conditional({ApiAuthConfiguration.PublicHttpRole.class, WorkerExecutionMode.V2Schema.class})
@Import({GateCommandController.class, OwnedGateAdmission.class, GateCommandStateWriter.class, GateCommandStatusReader.class,
        GateReadQueries.class, AiClarificationAccessPolicy.class,
        AiClarificationController.class, AiClarificationGateService.class, AuditTxService.class,
        WebhookPersistenceConfiguration.class, AfterCommitHookDispatcher.class, HookDispatchService.class,
        HookManagementService.class,
        GateDecisionPolicyService.class, GateReviewPolicyService.class, GateReviewOutcomeTxService.class,
        GateReviewController.class, GateReviewRestMapper.class, GateReviewQueryService.class, GateReviewService.class,
        GateReviewCommentService.class, GateReviewCommentContextSnapshot.class, GateReviewRequestReceiptService.class,
        GateReviewStateResultAssembler.class, GateReviewCommentResultAssembler.class, GateReviewRoleCandidates.class,
        ReviewDisplayNames.class,
        GateCommitIdentityResolver.class, GateReworkInstructionService.class, GateReviewInstructionBuilder.class,
        GateReviewDiscussionSnapshot.class, SettingsNormalizer.class, OwnedGateInputRepositoryImpl.class})
public class ApiGateCommandConfiguration {
    @Bean
    @ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
    @ConditionalOnMissingBean(ReworkCheckpointReader.class)
    ReworkCheckpointReader apiGateReworkCheckpointReader(CurrentRunLineService runLine, RunRepositoryRepository repositories,
            ExecutionAuditEventRepository audit, JsonPayloads json) {
        var workspace = new RunRepositoryWorkspaceService(repositories, () -> {
            throw new ConflictException("The Run has no recorded workspace");
        });
        return new ReworkCheckpointReader(runLine, workspace, audit, json);
    }
}
