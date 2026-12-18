package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.externalgate.ExternalGatePreflightController;
import ru.hgd.sdlc.adapters.rest.runtime.RunMcpPreflightController;
import ru.hgd.sdlc.adapters.rest.runtime.RunModelPreflightController;
import ru.hgd.sdlc.application.execution.service.RunMcpPreflightService;
import ru.hgd.sdlc.application.execution.service.RunModelPreflightService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGatePreflightService;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({RunModelPreflightController.class, RunModelPreflightService.class,
        RunMcpPreflightController.class, RunMcpPreflightService.class,
        ExternalGatePreflightController.class, ExternalGatePreflightService.class})
public class ApiRunPreflightConfiguration {
}
