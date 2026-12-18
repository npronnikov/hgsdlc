package ru.hgd.sdlc.application.settings;

public record RuntimeSettingsUpdatedEvent(boolean modelCatalogChanged, AcpCapacityLimits capacityLimits) {
    public RuntimeSettingsUpdatedEvent(boolean modelCatalogChanged) {
        this(modelCatalogChanged, null);
    }
}
