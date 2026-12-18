package ru.hgd.sdlc.application.settings.port.in;

import ru.hgd.sdlc.application.settings.CatalogRepairResult;
import ru.hgd.sdlc.application.settings.command.RepairCatalogCommand;

public interface CatalogRepairUseCase {
    CatalogRepairResult repairCatalog(RepairCatalogCommand command);
}
