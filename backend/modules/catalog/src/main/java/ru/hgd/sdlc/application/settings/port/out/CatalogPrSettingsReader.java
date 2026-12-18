package ru.hgd.sdlc.application.settings.port.out;

/** Read the current saved catalog destination without requiring credentials. */
public interface CatalogPrSettingsReader {
    String catalogRepoUrl();
    String catalogDefaultBranch();
}
