package ru.hgd.sdlc.adapters.rest.auth;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.auth.command.LoginCommand;
import ru.hgd.sdlc.application.auth.result.LoginResult;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Comparator;
import java.util.List;

@Component
public class AuthRestMapper {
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
        return new AuthUserResponse(user.getId(), user.getUsername(), primaryRole, roleNames);
    }
}
