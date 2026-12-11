package ru.hgd.sdlc.application.useractivity.model;

/** Кто выполняет действие: имя учётной записи и отображаемое имя на момент события. */
public record ActivityActor(String userId, String displayName) {
}
