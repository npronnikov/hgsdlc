package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceClient;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
class WorkerOwnerReadConfiguration {
    @Bean
    WorkerRouteDirectory workerRouteDirectory(WorkerRegistryRepository registry) {
        return new WorkerRouteDirectory(registry);
    }

    @Bean
    WorkerRunWorkspaceClient workerRunWorkspaceClient(RunWorkerQueueRepository queue, WorkerRouteDirectory routes,
            ObjectMapper mapper) {
        return new WorkerRunWorkspaceClient(queue, routes, mapper);
    }
}
