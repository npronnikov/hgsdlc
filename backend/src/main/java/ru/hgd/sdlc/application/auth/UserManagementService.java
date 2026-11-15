package ru.hgd.sdlc.application.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.command.ChangePasswordCommand;
import ru.hgd.sdlc.application.auth.command.CreateUserCommand;
import ru.hgd.sdlc.application.auth.command.DeleteUserCommand;
import ru.hgd.sdlc.application.auth.command.UpdateUserCommand;
import ru.hgd.sdlc.application.auth.port.in.UserManagementCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.UserManagementQueryUseCase;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.auth.result.UserResult;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class UserManagementService implements UserManagementQueryUseCase, UserManagementCommandUseCase {

    private static final Logger log = LoggerFactory.getLogger(UserManagementService.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final TeamRepository teamRepository;
    private final UserAccountPolicy userAccountPolicy;
    private final AuthSessionRepository sessionRepository;

    public UserManagementService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            TeamRepository teamRepository,
            UserAccountPolicy userAccountPolicy,
            AuthSessionRepository sessionRepository
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.teamRepository = teamRepository;
        this.userAccountPolicy = userAccountPolicy;
        this.sessionRepository = sessionRepository;
    }

    @Transactional(readOnly = true)
    public List<UserResult> listAll() {
        return userRepository.findAllByOrderByCreatedAtAsc().stream()
                .map(UserResult::new)
                .toList();
    }

    @Transactional
    public UserResult createUser(CreateUserCommand command) {
        String normalizedUsername = userAccountPolicy.normalizeUsername(command.username());
        String displayName = userAccountPolicy.normalizeDisplayName(command.displayName());
        String password = command.password();
        userAccountPolicy.validatePassword(password);
        if (userRepository.findByUsername(normalizedUsername).isPresent()) {
            throw new ConflictException("Username '" + normalizedUsername + "' is already taken");
        }

        RoleAssignment assignment = resolveRoleAssignment(
                command.roles(),
                command.globalRole(),
                command.teamRole(),
                command.teamId(),
                null,
                null,
                null
        );

        User user = User.builder()
                .id(UUID.randomUUID())
                .username(normalizedUsername)
                .displayName(displayName)
                .globalRole(assignment.globalRole())
                .teamRole(assignment.teamRole())
                .teamId(assignment.teamId())
                .passwordHash(passwordEncoder.encode(password))
                .roles(new HashSet<>(assignment.legacyRoles()))
                .role(assignment.primaryRole())
                .enabled(true)
                .createdAt(Instant.now())
                .build();

        User saved = userRepository.save(user);
        log.info("User created: username={}, roles={}", saved.getUsername(), saved.getRoles());
        return new UserResult(saved);
    }

    @Transactional
    public UserResult updateUser(UpdateUserCommand command) {
        UUID targetId = command.targetId();
        String callerUsername = command.callerUsername();
        String displayName = command.displayName();
        Boolean enabled = command.enabled();
        User user = userRepository.findById(targetId)
                .orElseThrow(() -> new NotFoundException("User not found: " + targetId));

        if (Boolean.FALSE.equals(enabled) && user.getUsername().equals(callerUsername)) {
            throw new ForbiddenException("You cannot disable your own account");
        }

        if (displayName != null) {
            if (displayName.isBlank()) {
                throw new ValidationException("Display name cannot be blank");
            }
            user.setDisplayName(displayName.trim());
        }

        if (command.roles() != null || command.globalRole() != null || command.teamRole() != null || command.teamId() != null) {
            RoleAssignment assignment = resolveRoleAssignment(
                    command.roles(),
                    command.globalRole(),
                    command.teamRole(),
                    command.teamId(),
                    user.getGlobalRole(),
                    user.getTeamRole(),
                    user.getTeamId()
            );
            user.setGlobalRole(assignment.globalRole());
            user.setTeamRole(assignment.teamRole());
            user.setTeamId(assignment.teamId());
            user.setRoles(new HashSet<>(assignment.legacyRoles()));
            user.setRole(assignment.primaryRole());
        }

        if (enabled != null) {
            user.setEnabled(enabled);
            // Отключение действует немедленно: все выданные сессии отзываем
            if (Boolean.FALSE.equals(enabled)) {
                sessionRepository.deleteByUserId(user.getId());
            }
        }

        User saved = userRepository.save(user);
        log.info("User updated: id={}, username={}", saved.getId(), saved.getUsername());
        return new UserResult(saved);
    }

    @Transactional
    public void changePassword(ChangePasswordCommand command) {
        UUID targetId = command.targetId();
        String newPassword = command.newPassword();
        userAccountPolicy.validatePassword(newPassword);

        User user = userRepository.findById(targetId)
                .orElseThrow(() -> new NotFoundException("User not found: " + targetId));

        user.setPasswordHash(passwordEncoder.encode(newPassword));
        userRepository.save(user);
        // Смена пароля инвалидирует входы со старым паролем
        sessionRepository.deleteByUserId(targetId);
        log.info("Password changed for user: id={}", targetId);
    }

    @Transactional
    public void deleteUser(DeleteUserCommand command) {
        UUID targetId = command.targetId();
        String callerUsername = command.callerUsername();
        User user = userRepository.findById(targetId)
                .orElseThrow(() -> new NotFoundException("User not found: " + targetId));

        if (user.getUsername().equals(callerUsername)) {
            throw new ForbiddenException("You cannot delete your own account");
        }

        sessionRepository.deleteByUserId(targetId);
        userRepository.delete(user);
        log.info("User deleted: id={}, username={}", targetId, user.getUsername());
    }

    private RoleAssignment resolveRoleAssignment(
            Set<Role> requestedRoles,
            GlobalRole requestedGlobalRole,
            TeamRole requestedTeamRole,
            UUID requestedTeamId,
            GlobalRole currentGlobalRole,
            TeamRole currentTeamRole,
            UUID currentTeamId
    ) {
        GlobalRole globalRole = requestedGlobalRole;
        TeamRole teamRole = requestedTeamRole;
        UUID teamId = requestedTeamId;

        if (requestedRoles != null) {
            if (requestedRoles.isEmpty()) {
                throw new ValidationException("At least one role is required");
            }
            globalRole = RoleAssignments.globalRole(requestedRoles);
            teamRole = resolveTeamRole(requestedRoles);
            if (teamRole == null) {
                teamId = null;
            }
        } else if (requestedGlobalRole != null || requestedTeamRole != null || requestedTeamId != null) {
            globalRole = requestedGlobalRole;
            teamRole = requestedTeamRole;
            teamId = requestedTeamId;
        } else {
            globalRole = currentGlobalRole;
            teamRole = currentTeamRole;
            teamId = currentTeamId;
        }

        if (globalRole != null && teamRole != null) {
            throw new ValidationException("global_role and team_role cannot both be set");
        }
        if (globalRole == null && teamRole == null) {
            throw new ValidationException("Either global_role or team_role is required");
        }
        if (teamRole != null && teamId == null) {
            throw new ValidationException("team_id is required for team_role");
        }
        if (teamRole == null && teamId != null) {
            throw new ValidationException("team_id requires team_role");
        }
        if (teamId != null && teamRepository.findById(teamId).isEmpty()) {
            throw new NotFoundException("Team not found: " + teamId);
        }

        Set<Role> legacyRoles = RoleAssignments.legacyRoles(globalRole, teamRole);
        Role primaryRole = RoleAssignments.primaryRole(legacyRoles);
        return new RoleAssignment(globalRole, teamRole, teamId, legacyRoles, primaryRole);
    }

    private TeamRole resolveTeamRole(Set<Role> roles) {
        Set<TeamRole> teamRoles = RoleAssignments.teamRoles(roles);
        if (teamRoles.size() > 1) {
            throw new ValidationException("Exactly one team role is allowed");
        }
        return teamRoles.stream().findFirst().orElse(null);
    }

    private record RoleAssignment(
            GlobalRole globalRole,
            TeamRole teamRole,
            UUID teamId,
            Set<Role> legacyRoles,
            Role primaryRole
    ) {}
}
