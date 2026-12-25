package ru.hgd.sdlc.application.useractivity.model;

/** Субъект журнала — тот, от кого записаны события: логин и имя, под которым он в них записан. */
public record UserActivityActor(String userId, String usernameSnapshot) {
}
