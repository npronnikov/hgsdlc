package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.runtime.RunModelPreflightController;
import ru.hgd.sdlc.application.execution.service.RunModelPreflightService;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({RunModelPreflightController.class, RunModelPreflightService.class})
public class ApiRunModelPreflightConfiguration {
}
