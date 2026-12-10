package ru.hgd.sdlc.application.settings;

public class CatalogOwnerUnavailableException extends RuntimeException {
    public CatalogOwnerUnavailableException() {
        super("The catalog mirror owner is unavailable");
    }
}
