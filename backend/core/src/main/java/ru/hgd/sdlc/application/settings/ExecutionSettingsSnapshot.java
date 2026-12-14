package ru.hgd.sdlc.application.settings;

/** Worker capacity from a single committed execution settings revision. */
public record ExecutionSettingsSnapshot(long revision, AcpCapacityLimits capacityLimits) {}
