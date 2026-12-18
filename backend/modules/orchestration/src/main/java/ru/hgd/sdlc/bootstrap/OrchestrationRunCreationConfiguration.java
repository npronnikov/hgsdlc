package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import ru.hgd.sdlc.application.execution.RunCreationTxService;
import ru.hgd.sdlc.application.execution.port.out.RunCreationPreparation;
import ru.hgd.sdlc.application.execution.service.RunCreationGuard;
import ru.hgd.sdlc.application.execution.service.RunCreationPreparationService;
import ru.hgd.sdlc.application.execution.service.RunCreationService;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRequestParameterService;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.project.port.in.ProjectTransactionQueries;

@Configuration(proxyBeanMethods = false)
@Import({OrchestrationIdempotencyConfiguration.class, RunCreationPreparationService.class, RuntimeStartupAdmission.class,
        RunCreationTxService.class, RunCreationGuard.class, CatalogExecutionSnapshots.class,
        AuditTxService.class, ExternalGateBindingService.class, ExternalGateRequestParameterService.class,
        StepContextResolver.class})
public class OrchestrationRunCreationConfiguration {
    @Bean
    RunCreationService runCreationService(RunCreationPreparation preparation, OperationGateway operations,
            ProjectTransactionQueries projects) {
        return new RunCreationService(preparation, operations, projects);
    }
}
