package ru.hgd.sdlc.application.execution.support;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.execution.result.GateReviewReadResult.RoleCandidate;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.RunEntity;

/** Eligible team members for an authorized review read; this never claims a role slot. */
@Component
public class GateReviewRoleCandidates {
    private final UserIdentityQueries users;
    private final ProjectRepository projects;

    public GateReviewRoleCandidates(UserIdentityQueries users, ProjectRepository projects) {
        this.users = users;
        this.projects = projects;
    }

    public List<RoleCandidate> resolve(RunEntity run, Set<TeamRole> roles) {
        var teamId = projects.findById(run.getProjectId()).map(project -> project.getTeamId()).orElse(null);
        if (teamId == null) return List.of();
        return users.findByTeamIdAndEnabledTrueOrderByCreatedAtAsc(teamId).stream()
                .filter(user -> user.isTeamUser() && roles.contains(user.getTeamRole()))
                .map(user -> new RoleCandidate(user.getId(), user.getTeamRole(), user.getUsername(),
                        user.getDisplayName() == null || user.getDisplayName().isBlank()
                                ? user.getUsername() : user.getDisplayName()))
                .sorted(Comparator.comparing(RoleCandidate::displayName, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(RoleCandidate::userId))
                .toList();
    }
}
