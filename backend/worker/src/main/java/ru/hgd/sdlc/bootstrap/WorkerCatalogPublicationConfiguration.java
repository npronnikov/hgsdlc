package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerCatalogPublicationController;
import ru.hgd.sdlc.application.catalog.workflow.McpFlowReferenceValidator;
import ru.hgd.sdlc.application.publication.CatalogGitClient;
import ru.hgd.sdlc.application.publication.CatalogYamlWriter;
import ru.hgd.sdlc.application.publication.DirectFlowPublicationService;
import ru.hgd.sdlc.application.publication.PublicationPipeline;
import ru.hgd.sdlc.application.publication.PublicationPrPollService;
import ru.hgd.sdlc.application.publication.PublicationRequestService;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.application.publication.PublicationTxService;
import ru.hgd.sdlc.application.settings.CatalogDestinationChangeGuard;
import ru.hgd.sdlc.application.settings.CatalogGitCommands;
import ru.hgd.sdlc.application.settings.CatalogScmProviderResolver;
import ru.hgd.sdlc.application.settings.RuntimeSettingsAssembler;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;

@Import({WorkerCatalogPublicationController.class, PublicationService.class, PublicationPipeline.class,
        PublicationPrPollService.class, PublicationTxService.class, CatalogGitClient.class, CatalogYamlWriter.class,
        CatalogGitCommands.class, CatalogScmProviderResolver.class, RuntimeSettingsAssembler.class,
        ScmProviderConfigService.class, CatalogDestinationChangeGuard.class, PublicationRequestService.class,
        DirectFlowPublicationService.class, McpFlowReferenceValidator.class})
public class WorkerCatalogPublicationConfiguration {
}
