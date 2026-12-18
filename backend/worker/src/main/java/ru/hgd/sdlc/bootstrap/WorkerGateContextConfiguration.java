package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.service.GateReviewCommentService;
import ru.hgd.sdlc.application.execution.service.LocalGateReviewCommentContext;
import ru.hgd.sdlc.application.execution.support.GateReviewCommentContextSnapshot;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService;

@Conditional(RuntimeRole.class)
@Import({WorkerGateReviewConfiguration.class, GateReviewCommentService.class,
        LocalGateReviewCommentContext.class, GateReviewPolicyService.class, GateReviewCommentContextSnapshot.class, GateReviewRequestReceiptService.class})
public class WorkerGateContextConfiguration {
}
