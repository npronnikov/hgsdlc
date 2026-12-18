package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;

@Configuration(proxyBeanMethods = false)
@Conditional(RuntimeRole.class)
@Import({OwnedRunStopService.class, WorkerSettingsConfiguration.class,
        WorkerOwnedDispatchConfiguration.class, WorkerDebugContinuationConfiguration.class})
class WorkerRuntimeConfiguration {
}
