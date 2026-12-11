package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunAccess;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceReadController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceWriteController;
import ru.hgd.sdlc.application.execution.service.RunCodeEditService;
import ru.hgd.sdlc.application.execution.service.RunCodeViewService;

@Configuration(proxyBeanMethods = false)
@Conditional(RuntimeRole.class)
@Import({WorkerRunWorkspaceReadController.class, WorkerRunWorkspaceWriteController.class, WorkerRunAccess.class,
        RunCodeViewService.class, RunCodeEditService.class})
public class WorkerRunWorkspaceConfiguration {
}
