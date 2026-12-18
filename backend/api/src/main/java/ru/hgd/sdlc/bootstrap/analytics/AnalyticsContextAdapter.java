package ru.hgd.sdlc.bootstrap.analytics;

import ru.hgd.sdlc.application.analytics.port.out.AnalyticsContext;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.team.port.in.TeamIdentityQueries;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import java.util.List;

/** Composition bridge to the current identity and project read ports. */
public class AnalyticsContextAdapter implements AnalyticsContext {
    private final TeamIdentityQueries teams;
    private final ProjectQueries projects;
    private final UserIdentityQueries users;

    public AnalyticsContextAdapter(TeamIdentityQueries teams, ProjectQueries projects, UserIdentityQueries users) {
        this.teams = teams;
        this.projects = projects;
        this.users = users;
    }

    @Override public List<Team> teams() {
        return teams.findAllByOrderByNameAsc().stream().map(team -> new Team(team.getId(), team.getName())).toList();
    }

    @Override public List<Project> projects() {
        return projects.findAllByOrderByUpdatedAtDesc().stream().map(project ->
                new Project(project.getId(), project.getTeamId(), project.getName())).toList();
    }

    @Override public List<Member> users() {
        return users.findAllByOrderByCreatedAtAsc().stream().map(user ->
                new Member(user.getUsername(), user.getDisplayName(), user.getTeamId(), user.isEnabled())).toList();
    }
}
