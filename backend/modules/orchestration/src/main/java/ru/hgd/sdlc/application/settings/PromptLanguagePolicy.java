package ru.hgd.sdlc.application.settings;

/** Normalizes the persisted prompt language setting without exposing unrelated application settings. */
public interface PromptLanguagePolicy {
    String normalizePromptLanguage(String language);
}
