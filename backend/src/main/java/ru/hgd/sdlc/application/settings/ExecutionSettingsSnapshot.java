package ru.hgd.sdlc.application.settings;

/** A single committed version of execution settings and its deployment profile manifest. */
public record ExecutionSettingsSnapshot(long revision, SettingsService.RuntimeSettings values, String profiles) {}
