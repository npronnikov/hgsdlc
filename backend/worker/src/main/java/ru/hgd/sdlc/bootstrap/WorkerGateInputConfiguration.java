package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.GateCommandStateWriter;
import ru.hgd.sdlc.application.execution.GateInputTxService;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputApplier;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputTransitions;
import ru.hgd.sdlc.application.execution.support.GateStepSummaryBuilder;
import ru.hgd.sdlc.application.execution.support.GateSubmissionValidator;
import ru.hgd.sdlc.application.execution.support.HumanInputArtifactResolver;

@Import({GateCommandStateWriter.class, GateInputTxService.class, OwnedGateInputApplier.class, OwnedGateInputTransitions.class,
        GateStepSummaryBuilder.class, GateSubmissionValidator.class, HumanInputArtifactResolver.class})
public class WorkerGateInputConfiguration {
}
