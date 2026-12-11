package ru.hgd.sdlc.application.settings;

/** Worker capacity and deployment profiles from a single committed execution settings revision. */
public record ExecutionSettingsSnapshot(long revision, AcpCapacityLimits capacityLimits, String profiles) {}
