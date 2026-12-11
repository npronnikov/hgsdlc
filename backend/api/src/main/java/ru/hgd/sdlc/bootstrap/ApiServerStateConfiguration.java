package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.runtime.ServerStateController;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricQueryService;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({ServerStateController.class, ServerMetricQueryService.class})
public class ApiServerStateConfiguration {
}
