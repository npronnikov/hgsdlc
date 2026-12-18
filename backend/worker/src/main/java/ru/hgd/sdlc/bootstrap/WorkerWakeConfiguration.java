package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;

@Configuration(proxyBeanMethods = false)
@Conditional(RuntimeRole.class)
public class WorkerWakeConfiguration {
    @Bean
    @Primary
    RunWorkerAdapter localOwnedRunWakeAdapter(ObjectProvider<OwnedRunDispatcher> dispatchers) {
        return runId -> {
            var dispatcher = dispatchers.getIfAvailable();
            if (dispatcher == null) {
                throw new RunWorkerUnavailableException("Worker dispatch is unavailable");
            }
            dispatcher.wake(runId);
        };
    }
}
