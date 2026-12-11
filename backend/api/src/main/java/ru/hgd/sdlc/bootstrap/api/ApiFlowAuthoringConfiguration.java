package ru.hgd.sdlc.bootstrap.api;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.CatalogOwnerHttp;
import ru.hgd.sdlc.adapters.internal.worker.WorkerCatalogPublicationClient;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.FlowController;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.FlowValidationController;
import ru.hgd.sdlc.adapters.rest.publication.FlowPublicationApprovalController;
import ru.hgd.sdlc.adapters.rest.publication.PublicationModerationController;
import ru.hgd.sdlc.adapters.rest.publication.PublicationReadController;
import ru.hgd.sdlc.adapters.rest.publication.PublicationRestMapper;
import ru.hgd.sdlc.application.catalog.workflow.FlowReferenceValidationService;
import ru.hgd.sdlc.application.catalog.workflow.FlowService;
import ru.hgd.sdlc.application.catalog.workflow.FlowValidationService;
import ru.hgd.sdlc.application.catalog.workflow.FlowValidator;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.McpFlowReferenceValidator;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.DirectFlowPublicationService;
import ru.hgd.sdlc.application.publication.FlowApprovalTransactions;
import ru.hgd.sdlc.application.publication.FlowPublicationApprovalService;
import ru.hgd.sdlc.application.publication.PublicationModerationService;
import ru.hgd.sdlc.application.publication.PublicationQueryService;
import ru.hgd.sdlc.application.publication.PublicationRequestService;
import ru.hgd.sdlc.application.publication.port.in.ApproveFlowPublicationUseCase;
import ru.hgd.sdlc.application.publication.port.out.CatalogPublicationOwner;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.bootstrap.AgentCatalogPersistenceConfiguration;
import ru.hgd.sdlc.bootstrap.PublicationPersistenceConfiguration;

@Configuration(proxyBeanMethods = false)
@Import({AgentCatalogPersistenceConfiguration.class, PublicationPersistenceConfiguration.class,
        FlowValidationController.class, FlowValidationService.class, FlowValidator.class,
        FlowController.class, FlowService.class, FlowReferenceValidationService.class, McpFlowReferenceValidator.class,
        PublicationRequestService.class, DirectFlowPublicationService.class,
        PublicationQueryService.class, PublicationReadController.class, FlowPublicationApprovalController.class,
        PublicationModerationService.class, PublicationModerationController.class, PublicationRestMapper.class,
        FlowApprovalTransactions.class, CatalogOwnerHttp.class, WorkerCatalogPublicationClient.class})
public class ApiFlowAuthoringConfiguration {
    @Bean
    ApproveFlowPublicationUseCase apiFlowPublicationApproval(PublicationRepository publications,
            WorkflowRepository workflows, FlowYamlParser flowYamlParser, FlowApprovalTransactions transactions,
            CatalogPublicationOwner owner) {
        return new FlowPublicationApprovalService(publications, workflows, flowYamlParser, transactions, owner);
    }
}
