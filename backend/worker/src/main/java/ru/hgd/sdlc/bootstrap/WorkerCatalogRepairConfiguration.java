package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerCatalogRepairController;
import ru.hgd.sdlc.application.settings.CatalogGitService;
import ru.hgd.sdlc.application.settings.CatalogService;
import ru.hgd.sdlc.application.settings.CatalogUpsertService;
import ru.hgd.sdlc.application.settings.CatalogValidationService;

@Import({WorkerCatalogRepairController.class, CatalogService.class, CatalogGitService.class,
        CatalogUpsertService.class, CatalogValidationService.class})
public class WorkerCatalogRepairConfiguration {
}
