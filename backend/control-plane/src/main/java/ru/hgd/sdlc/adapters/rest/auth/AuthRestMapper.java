package ru.hgd.sdlc.adapters.rest.auth;

import ru.hgd.sdlc.application.authz.AuthorizationService;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.auth.command.LoginCommand;
import ru.hgd.sdlc.application.auth.result.LoginResult;
import ru.hgd.sdlc.application.team.port.in.TeamIdentityQueries;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.team.Team;

import java.util.Comparator;
import java.util.List;

@Component("authRestMapper")
public class AuthRestMapper {
    private final TeamIdentityQueries teamRepository;
    private final AuthorizationService authorization;

    public AuthRestMapper(TeamIdentityQueries teamRepository, AuthorizationService authorization) {
        this.teamRepository = teamRepository;
        this.authorization = authorization;
    }

    public LoginCommand toLoginCommand(LoginRequest request) {
        return new LoginCommand(request.getUsername(), request.getPassword());
    }

    public AuthResponse toAuthResponse(LoginResult result) {
        return new AuthResponse(result.session().getToken(), toAuthUserResponse(result.session().getUser()));
    }

    public AuthUserResponse toAuthUserResponse(User user) {
        List<String> roleNames = user.getEffectiveRoles().stream()
                .map(Role::name)
                .sorted(Comparator.naturalOrder())
                .toList();
        String primaryRole = roleNames.contains(Role.ADMIN.name())
                ? Role.ADMIN.name()
                : (user.getRole() == null ? (roleNames.isEmpty() ? null : roleNames.get(0)) : user.getRole().name());
        Team team = user.getTeamId() == null ? null : teamRepository.findById(user.getTeamId()).orElse(null);
        AuthUserResponse response = new AuthUserResponse(user.getId(), user.getUsername(), primaryRole, roleNames);
        response.setGlobalRole(user.getGlobalRole() == null ? null : user.getGlobalRole().name());
        response.setTeamRole(user.getTeamRole() == null ? null : user.getTeamRole().name());
        response.setTeamId(user.getTeamId());
        response.setTeamName(team == null ? null : team.getName());
        response.setPermissions(authorization.permissions(user));
        return response;
    }
}
