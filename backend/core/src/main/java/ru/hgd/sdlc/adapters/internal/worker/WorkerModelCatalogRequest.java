package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.UUID;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record WorkerModelCatalogRequest(String workerId, UUID incarnationId, String codingAgent,
                                        long settingsRevision, UUID checkId) {
    public static final String PATH = "/internal/worker/model-catalog/refresh";
}
