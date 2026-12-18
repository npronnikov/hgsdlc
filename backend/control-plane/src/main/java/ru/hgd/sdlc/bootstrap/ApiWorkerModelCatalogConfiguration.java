package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerModelCatalogClient;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;

@Import({RunModelCatalogConfiguration.class, WorkerModelCatalogClient.class})
public class ApiWorkerModelCatalogConfiguration {
    @Bean
    @ConditionalOnMissingBean(CodingAgentModelCatalogPort.class)
    CodingAgentModelCatalogPort unavailableWorkerModelCatalog() {
        return codingAgent -> {
            throw RunModelException.catalogUnavailable();
        };
    }
}
