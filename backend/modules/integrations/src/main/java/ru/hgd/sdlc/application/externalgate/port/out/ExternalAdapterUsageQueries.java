package ru.hgd.sdlc.application.externalgate.port.out;

/** Run-owned binding checks needed to safely change or remove an integration adapter. */
public interface ExternalAdapterUsageQueries {
    boolean existsByAdapterId(String adapterId);

    boolean existsByAdapterIdAndActiveRun(String adapterId);
}
