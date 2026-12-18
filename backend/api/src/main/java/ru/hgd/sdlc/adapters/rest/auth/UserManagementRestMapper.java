package ru.hgd.sdlc.adapters.rest.auth;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.auth.command.ChangePasswordCommand;
import ru.hgd.sdlc.application.auth.command.CreateUserCommand;
import ru.hgd.sdlc.application.auth.command.DeleteUserCommand;
import ru.hgd.sdlc.application.auth.command.UpdateUserCommand;
import ru.hgd.sdlc.application.auth.result.UserResult;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Component
public class UserManagementRestMapper {
    public UserResponse toUserResponse(UserResult result, Team team) {
        return UserResponse.from(result.user(), team);
    }

    public CreateUserCommand toCreateCommand(CreateUserRequest request) {
        return new CreateUserCommand(
                request.username(),
                request.displayName(),
                request.password(),
                request.roles() == null ? null : parseRoles(request.roles()),
                parseGlobalRole(request.globalRole()),
                parseTeamRole(request.teamRole()),
                request.teamId()
        );
    }

    public UpdateUserCommand toUpdateCommand(UUID userId, UpdateUserRequest request, String callerUsername) {
        return new UpdateUserCommand(
                userId,
                callerUsername,
                request.displayName(),
                request.roles() == null ? null : parseRoles(request.roles()),
                parseGlobalRole(request.globalRole()),
                parseTeamRole(request.teamRole()),
                request.teamId(),
                request.enabled(),
                request.reason()
        );
    }

    public ChangePasswordCommand toChangePasswordCommand(UUID userId, ChangePasswordRequest request) {
        return new ChangePasswordCommand(userId, request.password());
    }

    public DeleteUserCommand toDeleteCommand(UUID userId, String callerUsername) {
        return new DeleteUserCommand(userId, callerUsername);
    }

    private Set<Role> parseRoles(List<String> roleNames) {
        if (roleNames == null || roleNames.isEmpty()) {
            throw new ValidationException("At least one role is required");
        }
        Set<Role> roles = new HashSet<>();
        for (String name : roleNames) {
            try {
                roles.add(Role.valueOf(name.trim().toUpperCase()));
            } catch (IllegalArgumentException e) {
                throw new ValidationException("Unknown role: " + name);
            }
        }
        return roles;
    }

    private GlobalRole parseGlobalRole(String rawRole) {
        if (rawRole == null || rawRole.isBlank()) {
            return null;
        }
        try {
            return GlobalRole.valueOf(rawRole.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new ValidationException("Unknown global_role: " + rawRole);
        }
    }

    private TeamRole parseTeamRole(String rawRole) {
        if (rawRole == null || rawRole.isBlank()) {
            return null;
        }
        String normalized = rawRole.trim().toUpperCase();
        if ("TECH_APPROVER".equals(normalized)) {
            normalized = TeamRole.TEAM_MEMBER.name();
        }
        try {
            return TeamRole.valueOf(normalized);
        } catch (IllegalArgumentException e) {
            throw new ValidationException("Unknown team_role: " + rawRole);
        }
    }
}
