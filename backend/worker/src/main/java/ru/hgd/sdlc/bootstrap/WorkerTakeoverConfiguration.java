package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerTakeoverController;
import ru.hgd.sdlc.application.execution.HumanTakeoverTxService;
import ru.hgd.sdlc.application.execution.service.HumanTakeoverService;
import ru.hgd.sdlc.application.execution.service.OwnedHumanTakeover;

@Import({WorkerTakeoverController.class, HumanTakeoverTxService.class, HumanTakeoverService.class, OwnedHumanTakeover.class})
public class WorkerTakeoverConfiguration {
}
