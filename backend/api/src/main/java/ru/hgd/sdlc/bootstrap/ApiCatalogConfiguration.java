package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import ru.hgd.sdlc.application.publication.CatalogGitClient;
import ru.hgd.sdlc.application.publication.CatalogYamlWriter;
import ru.hgd.sdlc.application.publication.PublicationPipeline;
import ru.hgd.sdlc.application.publication.PublicationPrPollService;
import ru.hgd.sdlc.application.settings.CatalogGitCommands;
import ru.hgd.sdlc.application.settings.CatalogPrSettingsAdapter;
import ru.hgd.sdlc.application.settings.CatalogScmProviderResolver;
import ru.hgd.sdlc.application.settings.CatalogService;
import ru.hgd.sdlc.application.settings.CatalogUpsertService;
import ru.hgd.sdlc.application.settings.CatalogValidationService;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnExpression("'${hgsdlc.application.role:standalone}' != 'worker'")
@Import({CatalogService.class, CatalogUpsertService.class, CatalogValidationService.class,
        CatalogGitCommands.class, CatalogGitClient.class, CatalogYamlWriter.class,
        CatalogScmProviderResolver.class, PublicationPipeline.class, PublicationPrPollService.class, CatalogPrSettingsAdapter.class})
public class ApiCatalogConfiguration {
    public ApiCatalogConfiguration(JobRegistry jobs) {
        if (jobs.legacyTimers()) {
            jobs.fixedDelay(SystemJobs.CATALOG_PR_QUEUE, PublicationPrPollService.class, job -> job::pollPrMergeStatus);
        }
    }
}
