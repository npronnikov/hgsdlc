package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerOwnerReadProof;
import ru.hgd.sdlc.application.auth.port.in.WorkerSessionQuery;
import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.RunWorkerWakeRouter;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
class WorkerOwnerReadConfiguration {
    @Bean
    WorkerRouteDirectory workerRouteDirectory(WorkerRegistryRepository registry, WorkerSettingQueries settings) {
        return new WorkerRouteDirectory(registry, settings);
    }

    @Bean
    WorkerHttpClient workerHttpClient(RunWorkerQueueRepository queue, WorkerRouteDirectory routes,
            ObjectMapper mapper, WorkerSessionQuery sessions, AuthorizationViews access,
            @Value("${runtime.external-gate.secret-store-encryption-key:}") String key) {
        return new WorkerHttpClient(queue, routes, mapper, new WorkerOwnerReadProof(key, sessions, access));
    }

    @Bean
    RunWorkerAdapter apiRunWakeAdapter(RunWorkerQueueRepository queue, WorkerRouteDirectory routes,
            WorkerHttpClient workerHttp) {
        return new RunWorkerWakeRouter(queue, routes, workerHttp);
    }
}
