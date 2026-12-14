package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.service.OwnedHumanGateOpening;
import ru.hgd.sdlc.application.execution.support.GateApprovalReviewTree;
import ru.hgd.sdlc.application.execution.support.GatePayloadBuilder;
import ru.hgd.sdlc.application.execution.support.GateSubmissionValidator;
import ru.hgd.sdlc.application.execution.support.HumanInputArtifactResolver;

@Configuration(proxyBeanMethods = false)
@Import({WorkerGateReviewConfiguration.class, OwnedHumanGateOpening.class, GateTxService.class,
        GateApprovalReviewTree.class, GatePayloadBuilder.class, GateSubmissionValidator.class,
        HumanInputArtifactResolver.class})
public class WorkerHumanGateOpeningConfiguration {
}
