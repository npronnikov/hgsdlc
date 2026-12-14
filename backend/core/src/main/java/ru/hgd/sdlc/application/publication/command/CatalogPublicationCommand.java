package ru.hgd.sdlc.application.publication.command;

import ru.hgd.sdlc.domain.publication.PublicationEntityType;

import java.util.UUID;

public record CatalogPublicationCommand(Action action, PublicationEntityType entityType,
                                        String entityId, String version, UUID versionId) {
    public enum Action {
        APPROVE, RETRY
    }
}
