package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.port.out.RunCreationPreparation;
import ru.hgd.sdlc.application.execution.service.RunCreationPreparationService;
import ru.hgd.sdlc.application.execution.service.RunCreationService;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.project.port.in.ProjectTransactionQueries;

@Configuration(proxyBeanMethods = false)
@Import({OrchestrationIdempotencyConfiguration.class, RunCreationTransactionConfiguration.class,
        RunLaunchDataConfiguration.class, RunCreationPreparationService.class, RuntimeStartupAdmission.class})
public class RunCreationConfiguration {
    @Bean
    RunCreationService runCreationService(RunCreationPreparation preparation, OperationGateway operations,
            ProjectTransactionQueries projects) {
        return new RunCreationService(preparation, operations, projects);
    }
}
