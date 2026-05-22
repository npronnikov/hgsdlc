package ru.hgd.sdlc.application.settings.port.in;

import ru.hgd.sdlc.application.settings.CatalogService;
import ru.hgd.sdlc.application.settings.command.RepairCatalogCommand;

public interface CatalogRepairUseCase {
    CatalogService.RepairResult repairCatalog(RepairCatalogCommand command);
}
