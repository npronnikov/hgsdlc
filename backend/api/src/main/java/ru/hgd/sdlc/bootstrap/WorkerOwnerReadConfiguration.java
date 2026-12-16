package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerWakeHttpClient;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.RunWorkerWakeRouter;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobConfiguration;

@Configuration(proxyBeanMethods = false)
@Import(SystemJobConfiguration.class)
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
class WorkerOwnerReadConfiguration {
    @Bean
    WorkerRouteDirectory workerRouteDirectory(WorkerRegistryRepository registry, SettingsRepository settings) {
        return new WorkerRouteDirectory(registry, settings);
    }

    @Bean
    WorkerRunWorkspaceClient workerRunWorkspaceClient(RunWorkerQueueRepository queue, WorkerRouteDirectory routes,
            ObjectMapper mapper) {
        return new WorkerRunWorkspaceClient(queue, routes, mapper);
    }

    @Bean
    @Primary
    RunWorkerAdapter apiRunWakeAdapter(RunWorkerQueueRepository queue, WorkerRouteDirectory routes, ObjectMapper mapper) {
        return new RunWorkerWakeRouter(queue, routes, new WorkerWakeHttpClient(mapper));
    }
}
