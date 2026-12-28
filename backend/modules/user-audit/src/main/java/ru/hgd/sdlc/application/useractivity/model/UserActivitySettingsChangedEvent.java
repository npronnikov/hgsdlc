package ru.hgd.sdlc.application.useractivity.model;

/** Настройки журнала действий изменились: действующие значения надо перечитать из базы. */
public record UserActivitySettingsChangedEvent() {

    /** Канал, которым об изменении узнают другие экземпляры Control Plane на PostgreSQL. */
    public static final String CHANNEL = "hgsdlc_user_activity_settings_v1";
}
