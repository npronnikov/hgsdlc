package ru.hgd.sdlc.worker.application.result;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.UUID;
import ru.hgd.sdlc.worker.domain.LabRunEntity;

/** Committed state returned by a command. The REST adapter maps it to the endpoint response. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record RunActionResult(UUID runId, LabRunEntity.Status status, UUID gateId, long gateVersion) {
    public RunActionResult(UUID runId, LabRunEntity.Status status) {
        this(runId, status, null, 0);
    }
}
