package ru.hgd.sdlc.application.settings.port.out;

/** The configuration store adapter implements separated read and mutation contracts. */
public interface SettingsRepository extends WorkerSettingQueries, SettingsCommands {
}
