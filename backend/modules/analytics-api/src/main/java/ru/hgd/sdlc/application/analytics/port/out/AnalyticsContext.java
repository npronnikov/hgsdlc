package ru.hgd.sdlc.application.analytics.port.out;

import java.util.List;
import java.util.UUID;

/** Compact, ordered reference data supplied by identity and project owners. */
public interface AnalyticsContext {
    List<Team> teams();
    List<Project> projects();
    List<Member> users();

    record Team(UUID id, String name) {}
    record Project(UUID id, UUID teamId, String name) {}
    record Member(String username, String displayName, UUID teamId, boolean enabled) {}
}
