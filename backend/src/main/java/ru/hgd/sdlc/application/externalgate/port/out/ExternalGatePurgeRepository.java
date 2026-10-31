package ru.hgd.sdlc.application.externalgate.port.out;

import java.util.List;
import java.util.UUID;

public interface ExternalGatePurgeRepository {
    void purgeByRunIds(List<UUID> runIds);

    void finalizeDeletedAdapters();
}
