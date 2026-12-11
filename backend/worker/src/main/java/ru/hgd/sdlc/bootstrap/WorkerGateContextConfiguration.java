package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateContextController;
import ru.hgd.sdlc.adapters.persistence.execution.GateReviewCommentRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.GateReviewCycleRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.GateReviewSlotRepositoryImpl;
import ru.hgd.sdlc.application.execution.service.GateReviewCommentService;
import ru.hgd.sdlc.application.execution.service.LocalGateReviewCommentContext;
import ru.hgd.sdlc.application.execution.support.GateReviewCommentContextSnapshot;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService;

@Import({WorkerGateContextController.class, GateReviewCommentService.class, LocalGateReviewCommentContext.class,
        GateReviewPolicyService.class, GateReviewCommentContextSnapshot.class, GateReviewRequestReceiptService.class,
        GateReviewCommentRepositoryImpl.class, GateReviewCycleRepositoryImpl.class, GateReviewSlotRepositoryImpl.class})
public class WorkerGateContextConfiguration {
}
