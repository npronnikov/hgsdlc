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
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.auth.result.UserResult;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.suite.BenchGatePolicyService;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.team.Team;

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

    public UserManagementService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            TeamRepository teamRepository
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.teamRepository = teamRepository;
    }

    @Transactional(readOnly = true)
    public List<UserResult> listAll() {
        return userRepository.findAllByOrderByCreatedAtAsc().stream()
                .map(UserResult::new)
                .toList();
    }

    @Transactional
    public UserResult createUser(CreateUserCommand command) {
        String username = command.username();
        String displayName = command.displayName();
        String password = command.password();
        if (username == null || username.isBlank()) {
            throw new ValidationException("Username is required");
        }
        if (displayName == null || displayName.isBlank()) {
            throw new ValidationException("Display name is required");
        }
        if (password == null || password.isBlank()) {
            throw new ValidationException("Password is required");
        }
        if (password.length() < 6) {
            throw new ValidationException("Password must be at least 6 characters");
        }

        String normalizedUsername = username.trim().toLowerCase();
        // суррогатный актор диспетчера бенчмарка: реальный пользователь с таким логином
        // обходил бы политику AUTO_APPROVE-гейтов и подменял диспетчер в аудите
        if (BenchGatePolicyService.SYSTEM_USERNAME.equals(normalizedUsername)) {
            throw new ValidationException("Username 'benchmark-system' is reserved for the benchmark dispatcher");
        }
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
                .displayName(displayName.trim())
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
        }

        User saved = userRepository.save(user);
        log.info("User updated: id={}, username={}", saved.getId(), saved.getUsername());
        return new UserResult(saved);
    }

    @Transactional
    public void changePassword(ChangePasswordCommand command) {
        UUID targetId = command.targetId();
        String newPassword = command.newPassword();
        if (newPassword == null || newPassword.isBlank()) {
            throw new ValidationException("Password is required");
        }
        if (newPassword.length() < 6) {
            throw new ValidationException("Password must be at least 6 characters");
        }

        User user = userRepository.findById(targetId)
                .orElseThrow(() -> new NotFoundException("User not found: " + targetId));

        user.setPasswordHash(passwordEncoder.encode(newPassword));
        userRepository.save(user);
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
            globalRole = resolveGlobalRole(requestedRoles);
            teamRole = resolveTeamRole(requestedRoles);
            if (teamRole != null) {
                teamId = teamId != null ? teamId : resolveDefaultTeam().getId();
            } else {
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

        LinkedHashSet<Role> legacyRoles = new LinkedHashSet<>();
        if (globalRole == GlobalRole.ADMIN) {
            legacyRoles.add(Role.ADMIN);
        }
        if (globalRole == GlobalRole.FLOW_CONFIGURATOR) {
            legacyRoles.add(Role.FLOW_CONFIGURATOR);
        }
        if (teamRole == TeamRole.PRODUCT_OWNER) {
            legacyRoles.add(Role.PRODUCT_OWNER);
        }
        if (teamRole == TeamRole.TEAM_MEMBER) {
            legacyRoles.add(Role.TEAM_MEMBER);
        }
        Role primaryRole = legacyRoles.contains(Role.ADMIN)
                ? Role.ADMIN
                : legacyRoles.stream().findFirst().orElse(Role.FLOW_CONFIGURATOR);
        return new RoleAssignment(globalRole, teamRole, teamId, legacyRoles, primaryRole);
    }

    private GlobalRole resolveGlobalRole(Set<Role> roles) {
        if (roles.contains(Role.ADMIN)) {
            return GlobalRole.ADMIN;
        }
        if (roles.contains(Role.FLOW_CONFIGURATOR)) {
            return GlobalRole.FLOW_CONFIGURATOR;
        }
        return null;
    }

    private TeamRole resolveTeamRole(Set<Role> roles) {
        if (roles.contains(Role.PRODUCT_OWNER)) {
            return TeamRole.PRODUCT_OWNER;
        }
        if (roles.contains(Role.TEAM_MEMBER) || roles.contains(Role.TECH_APPROVER)) {
            return TeamRole.TEAM_MEMBER;
        }
        return null;
    }

    private Team resolveDefaultTeam() {
        return teamRepository.findDefaultTeam()
                .orElseThrow(() -> new NotFoundException("Default team not found"));
    }

    private record RoleAssignment(
            GlobalRole globalRole,
            TeamRole teamRole,
            UUID teamId,
            Set<Role> legacyRoles,
            Role primaryRole
    ) {}
}
