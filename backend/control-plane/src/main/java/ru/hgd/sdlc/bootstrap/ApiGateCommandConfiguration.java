package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.external.ExternalGateCommandController;
import ru.hgd.sdlc.adapters.rest.external.ExternalGateCommands;
import ru.hgd.sdlc.adapters.rest.external.ExternalGateReadController;
import ru.hgd.sdlc.adapters.rest.external.ExternalGateQueryService;
import ru.hgd.sdlc.adapters.persistence.execution.OwnedGateInputRepositoryImpl;
import ru.hgd.sdlc.adapters.rest.runtime.AiClarificationController;
import ru.hgd.sdlc.adapters.rest.runtime.GateCommandController;
import ru.hgd.sdlc.adapters.rest.runtime.GateReviewController;
import ru.hgd.sdlc.adapters.rest.runtime.GateReviewRestMapper;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.GateCommandStateWriter;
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
import ru.hgd.sdlc.application.execution.support.GateCommitIdentityResolver;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateReviewCommentContextSnapshot;
import ru.hgd.sdlc.application.execution.support.GateReviewDiscussionSnapshot;
import ru.hgd.sdlc.application.execution.support.GateReviewInstructionBuilder;
import ru.hgd.sdlc.application.execution.support.GateReviewOutcomeTxService;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService;
import ru.hgd.sdlc.application.execution.support.GateReviewRoleCandidates;
import ru.hgd.sdlc.application.execution.support.ReviewDisplayNames;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.application.webhook.service.HookManagementService;


@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({ExternalGateReadController.class, ExternalGateQueryService.class,
        ExternalGateCommandController.class, ExternalGateCommands.class,
        ApiReworkCheckpointConfiguration.class, GateCommandController.class, OwnedGateAdmission.class, GateCommandStateWriter.class, GateCommandStatusReader.class,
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
        GateReviewDiscussionSnapshot.class, RunGitIdentityConfiguration.class, OwnedGateInputRepositoryImpl.class})
public class ApiGateCommandConfiguration {
}
