package ru.hgd.sdlc.bootstrap.api;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.runtime.DebugContinuationController;
import ru.hgd.sdlc.application.execution.service.DebugContinuationReceipts;
import ru.hgd.sdlc.bootstrap.ApiAuthConfiguration;

@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({DebugContinuationController.class, DebugContinuationReceipts.class})
public class ApiDebugContinuationConfiguration {
}
