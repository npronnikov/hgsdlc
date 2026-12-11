package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.execution.GateReviewCycleRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.GateReviewSlotRepositoryImpl;
import ru.hgd.sdlc.application.execution.GateApprovalTxService;
import ru.hgd.sdlc.application.execution.support.GateReviewOutcomeTxService;
import ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService;

@Import({GateApprovalTxService.class, GateReviewRequestReceiptService.class, GateReviewOutcomeTxService.class,
        GateReviewCycleRepositoryImpl.class, GateReviewSlotRepositoryImpl.class})
public class WorkerGateApprovalTransactionConfiguration {
}
