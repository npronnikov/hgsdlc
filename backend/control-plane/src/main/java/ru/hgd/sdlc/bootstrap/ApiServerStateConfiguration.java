package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeMonitoringController;
import ru.hgd.sdlc.adapters.rest.runtime.ServerStateController;
import ru.hgd.sdlc.adapters.rest.runtime.WorkerRecoveryController;
import ru.hgd.sdlc.application.execution.service.WorkerOperatorRecovery;
import ru.hgd.sdlc.adapters.rest.settings.AppLogsController;
import ru.hgd.sdlc.application.serverstate.service.RuntimeMonitoringService;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricQueryService;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({ServerStateController.class, WorkerRecoveryController.class, WorkerOperatorRecovery.class,
        ServerMetricQueryService.class, RuntimeMonitoringController.class,
        RuntimeMonitoringService.class, AppLogsController.class})
public class ApiServerStateConfiguration {
}
