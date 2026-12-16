package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Selection;

import java.time.Duration;
import java.util.UUID;

public interface WorkerModelCatalogRefresh {
    Duration REQUEST_TIMEOUT = Duration.ofSeconds(40);

    boolean refresh(Selection selection, UUID checkId);
}
