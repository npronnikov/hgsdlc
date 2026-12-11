package ru.hgd.sdlc.application.settings;

import ru.hgd.sdlc.domain.shared.ConflictException;

public class CatalogPrPendingException extends ConflictException {
    public CatalogPrPendingException() {
        super("Merge or close open catalog PRs and wait for their statuses to update.");
    }
}
