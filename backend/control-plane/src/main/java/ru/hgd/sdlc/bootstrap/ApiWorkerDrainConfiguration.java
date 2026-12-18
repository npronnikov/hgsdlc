package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.runtime.WorkerDrainController;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

@Configuration(proxyBeanMethods = false)
@Conditional({ApiAuthConfiguration.PublicHttpRole.class, WorkerExecutionMode.V2Schema.class})
@Import(WorkerDrainController.class)
public class ApiWorkerDrainConfiguration {
}
