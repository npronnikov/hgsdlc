package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import ru.hgd.sdlc.application.execution.port.out.OwnedExternalGateAction;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWorker;


@Configuration(proxyBeanMethods = false)
@Conditional({WorkerExecutionMode.Managed.class, RuntimeRole.class})
@Import({OwnedRunStopService.class, WorkerSettingsConfiguration.class,
        WorkerOwnedDispatchConfiguration.class, WorkerRuntimeTimersConfiguration.class})
class WorkerRuntimeConfiguration {
    @Bean
    @Conditional(WorkerExecutionMode.PreviousSchema.class)
    OwnedExternalGateAction ownedExternalGateAction(ObjectProvider<OwnedExternalGateWorker> gates) {
        return work -> gates.getObject().process(work);
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "standalone", matchIfMissing = true)
    RunWorkerAdapter localOwnedRunWakeAdapter(ObjectProvider<OwnedRunDispatcher> dispatchers) {
        return runId -> dispatchers.getObject().wake(runId);
    }
}
