package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.publication.command.CatalogPublicationCommand;
import ru.hgd.sdlc.application.publication.command.CatalogPublicationCommand.Action;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;

import java.util.UUID;

record WorkerCatalogPublicationRequest(
        @JsonProperty("worker_id") @NotBlank @Size(max = 160) String workerId,
        @JsonProperty("incarnation_id") @NotNull UUID incarnationId,
        @NotNull Action action,
        @JsonProperty("entity_type") @NotNull PublicationEntityType entityType,
        @JsonProperty("entity_id") @NotBlank @Size(max = 255) String entityId,
        @NotBlank @Size(max = 64) String version,
        @JsonProperty("version_id") @NotNull UUID versionId
) {
    static final String PATH = "/internal/worker/catalog/publications";

    WorkerCatalogPublicationRequest(Identity worker, CatalogPublicationCommand command) {
        this(worker.workerId(), worker.incarnationId(), command.action(), command.entityType(), command.entityId(),
                command.version(), command.versionId());
    }

    CatalogPublicationCommand command() {
        return new CatalogPublicationCommand(action, entityType, entityId, version, versionId);
    }

    Identity identity() {
        return new Identity(workerId, incarnationId);
    }
}
