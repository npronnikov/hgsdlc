package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerMetricExecutionFacts;
import ru.hgd.sdlc.application.serverstate.port.out.ExecutionSettingsRevisionQuery;

@Configuration(proxyBeanMethods = false)
@Import(WorkerMetricExecutionFacts.class)
public class WorkerMetricExecutionConfiguration {
    @Bean
    ExecutionSettingsRevisionQuery executionSettingsRevisionQuery(WorkerMetricExecutionFacts facts) {
        return facts::readRevision;
    }
}
