package ru.hgd.sdlc.application.catalog;

/** VARCHAR length semantics of the active storage engine. */
public enum CatalogTextLength {
    CODE_POINTS,
    UTF16_UNITS;

    public int count(String value) {
        return this == UTF16_UNITS ? value.length() : value.codePointCount(0, value.length());
    }
}
