package ru.hgd.sdlc.bootstrap;

import ru.hgd.sdlc.application.externalgate.service.ExternalGateRunViews;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.externalgate.ExternalGateCallbackController;
import ru.hgd.sdlc.adapters.rest.externalgate.ExternalGateRunController;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchRetry;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({ExternalGateCallbackConfiguration.class, ExternalGateCallbackController.class,
        ExternalGateRunController.class, ExternalGateRunViews.class, ExternalGateDispatchRetry.class, AuditTxService.class})
public class ApiExternalGateCallbackConfiguration {
}
