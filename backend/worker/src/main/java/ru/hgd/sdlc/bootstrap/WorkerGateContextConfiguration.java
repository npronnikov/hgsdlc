package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateContextController;
import ru.hgd.sdlc.application.execution.service.GateReviewCommentService;
import ru.hgd.sdlc.application.execution.service.LocalGateReviewCommentContext;
import ru.hgd.sdlc.application.execution.support.GateReviewCommentContextSnapshot;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService;

@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
@Import({WorkerGateContextController.class, WorkerGateReviewConfiguration.class, GateReviewCommentService.class,
        LocalGateReviewCommentContext.class, GateReviewPolicyService.class, GateReviewCommentContextSnapshot.class, GateReviewRequestReceiptService.class})
public class WorkerGateContextConfiguration {
}
