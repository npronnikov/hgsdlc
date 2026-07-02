package ru.hgd.sdlc.adapters.rest.team;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.team.TeamService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.team.Team;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/teams")
public class TeamController {
    private final TeamService teamService;
    private final AuthorizationService authorizationService;

    public TeamController(TeamService teamService, AuthorizationService authorizationService) {
        this.teamService = teamService;
        this.authorizationService = authorizationService;
    }

    @GetMapping
    public List<TeamResponse> list(@AuthenticationPrincipal User user) {
        authorizationService.requireAuthenticated(user, "Authentication is required to view teams");
        return teamService.list().stream().map(TeamResponse::from).toList();
    }

    public record TeamResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("name") String name,
            @JsonProperty("default_team") boolean defaultTeam,
            @JsonProperty("status") String status,
            @JsonProperty("resource_version") long resourceVersion
    ) {
        static TeamResponse from(Team team) {
            return new TeamResponse(
                    team.getId(),
                    team.getName(),
                    team.isDefaultTeam(),
                    team.getStatus() == null ? null : team.getStatus().name().toLowerCase(),
                    team.getResourceVersion()
            );
        }
    }
}
