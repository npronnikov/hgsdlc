package ru.hgd.sdlc.adapters.rest.team;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.team.TeamService;
import ru.hgd.sdlc.application.team.command.CreateTeamCommand;
import ru.hgd.sdlc.application.team.command.UpdateTeamCommand;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.team.TeamStatus;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/teams")
public class AdminTeamController {
    private final TeamService teamService;
    private final AuthorizationService authorizationService;

    public AdminTeamController(TeamService teamService, AuthorizationService authorizationService) {
        this.teamService = teamService;
        this.authorizationService = authorizationService;
    }

    @GetMapping
    public List<TeamController.TeamResponse> list(@AuthenticationPrincipal User caller) {
        authorizationService.requireUsersManage(caller);
        return teamService.list().stream().map(TeamController.TeamResponse::from).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TeamController.TeamResponse create(
            @RequestBody CreateTeamRequest request,
            @AuthenticationPrincipal User caller
    ) {
        authorizationService.requireUsersManage(caller);
        return TeamController.TeamResponse.from(teamService.create(new CreateTeamCommand(
                request == null ? null : request.name()
        )));
    }

    @PatchMapping("/{teamId}")
    public TeamController.TeamResponse update(
            @PathVariable UUID teamId,
            @RequestBody UpdateTeamRequest request,
            @AuthenticationPrincipal User caller
    ) {
        authorizationService.requireUsersManage(caller);
        return TeamController.TeamResponse.from(teamService.update(new UpdateTeamCommand(
                teamId,
                request == null ? null : request.name(),
                parseStatus(request == null ? null : request.status()),
                request == null ? null : request.resourceVersion()
        )));
    }

    private TeamStatus parseStatus(String value) {
        if (value == null) {
            return null;
        }
        try {
            return TeamStatus.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("status must be ACTIVE or ARCHIVED");
        }
    }
}
