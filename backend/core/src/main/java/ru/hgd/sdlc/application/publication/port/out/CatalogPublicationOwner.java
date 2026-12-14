package ru.hgd.sdlc.application.publication.port.out;

import ru.hgd.sdlc.application.publication.command.CatalogPublicationCommand;

/** Handoff for the Git-backed publication commands from an API-only process. */
public interface CatalogPublicationOwner {
    <T> T execute(CatalogPublicationCommand command, Class<T> resultType);
}
