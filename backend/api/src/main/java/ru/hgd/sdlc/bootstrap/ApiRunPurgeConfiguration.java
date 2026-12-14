package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGatePurgeRepositoryImpl;
import ru.hgd.sdlc.adapters.rest.runtime.RunPurgeController;
import ru.hgd.sdlc.application.execution.service.RunCleanupService;
import ru.hgd.sdlc.application.execution.service.RunCleanupTxService;

@Import({RunPurgeController.class, RunCleanupService.class, RunCleanupTxService.class, ExternalGatePurgeRepositoryImpl.class})
public class ApiRunPurgeConfiguration {
}
