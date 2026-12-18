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
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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
    private final UserActivityRecorder activityRecorder;

    public UserManagementService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            TeamRepository teamRepository,
            UserAccountPolicy userAccountPolicy,
            AuthSessionRepository sessionRepository,
            UserActivityRecorder activityRecorder
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.teamRepository = teamRepository;
        this.userAccountPolicy = userAccountPolicy;
        this.sessionRepository = sessionRepository;
        this.activityRecorder = activityRecorder;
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
        recordAccountEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.user.created", saved,
                assignmentDetails(saved.getGlobalRole(), saved.getTeamRole(), saved.getTeamId()));
        if (saved.getTeamId() != null) {
            recordMembershipEvent(saved, null, saved.getTeamId(), null, saved.getTeamRole());
        }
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

        GlobalRole globalRoleBefore = user.getGlobalRole();
        TeamRole teamRoleBefore = user.getTeamRole();
        UUID teamIdBefore = user.getTeamId();
        String displayNameBefore = user.getDisplayName();
        boolean enabledBefore = user.isEnabled();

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

        long revokedSessions = 0;
        if (enabled != null) {
            user.setEnabled(enabled);
            // Отключение действует немедленно: все выданные сессии отзываем
            if (Boolean.FALSE.equals(enabled)) {
                revokedSessions = sessionRepository.deleteByUserId(user.getId());
            }
        }

        User saved = userRepository.save(user);
        log.info("User updated: id={}, username={}", saved.getId(), saved.getUsername());

        // Изменение ролей — отдельное событие: для расследования «кто выдал права» это важнее прочих полей
        Map<String, Object> roleChanges = new LinkedHashMap<>();
        putChange(roleChanges, "global_role", globalRoleBefore, saved.getGlobalRole());
        putChange(roleChanges, "team_role", teamRoleBefore, saved.getTeamRole());
        putChange(roleChanges, "team_id", teamIdBefore, saved.getTeamId());
        if (!roleChanges.isEmpty()) {
            recordAccountEvent(UserActivityType.ADMIN_ROLE_CHANGED, "admin.user.role_changed", saved, roleChanges);
        }
        // состав команды меняется вместе с учётной записью — ищут его по команде и по логину сотрудника
        if (roleChanges.containsKey("team_id") || roleChanges.containsKey("team_role")) {
            recordMembershipEvent(saved, teamIdBefore, saved.getTeamId(), teamRoleBefore, saved.getTeamRole());
        }
        Map<String, Object> accountChanges = new LinkedHashMap<>();
        putChange(accountChanges, "display_name", displayNameBefore, saved.getDisplayName());
        if (enabledBefore != saved.isEnabled()) {
            // блокировка и разблокировка — отдельные действия: их ищут не по полю, а по событию
            boolean blocked = !saved.isEnabled();
            accountChanges.put("enabled", change(enabledBefore, saved.isEnabled()));
            accountChanges.put("block_status", blocked ? "blocked" : "active");
            // блокировка отзывает все входы пользователя: в журнале видно, сколько сессий прервано
            accountChanges.put("sessions_terminated", revokedSessions);
            // причина блокировки — запись журнала: у учётной записи для неё нет места
            if (command.reason() != null && !command.reason().isBlank()) {
                accountChanges.put("reason", command.reason().strip());
            }
            recordAccountEvent(UserActivityType.ADMIN_USER_CHANGED,
                    blocked ? "admin.user.blocked" : "admin.user.unblocked", saved, accountChanges);
            if (blocked) {
                recordSessionsTerminated(saved, "user_blocked", revokedSessions);
            }
        } else if (!accountChanges.isEmpty()) {
            recordAccountEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.user.updated", saved, accountChanges);
        }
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
        long revokedSessions = sessionRepository.deleteByUserId(targetId);
        log.info("Password changed for user: id={}", targetId);
        recordAccountEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.user.password_changed", user,
                Map.of("sessions_terminated", revokedSessions));
        recordSessionsTerminated(user, "password_changed", revokedSessions);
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

        long revokedSessions = sessionRepository.deleteByUserId(targetId);
        userRepository.delete(user);
        log.info("User deleted: id={}, username={}", targetId, user.getUsername());
        if (user.getTeamId() != null) {
            recordMembershipEvent(user, user.getTeamId(), null, user.getTeamRole(), null);
        }
        recordAccountEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.user.deleted", user,
                assignmentDetails(user.getGlobalRole(), user.getTeamRole(), user.getTeamId()));
        recordSessionsTerminated(user, "user_deleted", revokedSessions);
    }

    /**
     * Принудительно прерванные входы — отдельное событие на операцию: одна причина и число сессий,
     * которых лишился пользователь. Актёр и сессия — запрос администратора, объект — учётная запись,
     * её логик — и в деталях. Тип — «сессия закончилась без выхода пользователя»: выходом ({@code LOGOUT})
     * событие быть не может, иначе оно читается как выход самого администратора.
     */
    private void recordSessionsTerminated(User target, String cause, long sessions) {
        if (sessions <= 0) {
            return;
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("account", target.getUsername());
        details.put("cause", cause);
        details.put("sessions_terminated", sessions);
        activityRecorder.record(UserActivityRecord.builder()
                .type(UserActivityType.SESSION_EXPIRED)
                .action("auth.session.terminated")
                .entityType("user")
                .entityId(target.getId().toString())
                .entityTitle(target.getUsername())
                .details(details)
                .build());
    }

    /**
     * Событие о составе команды: логин сотрудника, команды и роль до и после. Сущность — команда,
     * в которую сотрудник входит (или из которой его вывели).
     */
    private void recordMembershipEvent(User member, UUID teamBefore, UUID teamAfter,
                                      TeamRole roleBefore, TeamRole roleAfter) {
        UUID team = teamAfter != null ? teamAfter : teamBefore;
        Map<UUID, String> teamNames = new LinkedHashMap<>();
        if (teamBefore != null) {
            teamNames.put(teamBefore, null);
        }
        if (teamAfter != null) {
            teamNames.put(teamAfter, null);
        }
        try {
            teamRepository.findAllById(teamNames.keySet()).forEach(found -> teamNames.put(found.getId(), found.getName()));
        } catch (RuntimeException lookupFailure) {
            log.debug("Team names for the activity journal are unavailable: {}", lookupFailure.getMessage());
        }
        String action;
        if (teamBefore == null) {
            action = "teams.member_added";
        } else if (teamAfter == null) {
            action = "teams.member_removed";
        } else if (!teamBefore.equals(teamAfter)) {
            action = "teams.member_moved";
        } else {
            action = "teams.member_role_changed";
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("object_login", member.getUsername());
        details.put("team_id", change(teamBefore, teamAfter));
        details.put("team", change(teamNames.get(teamBefore), teamNames.get(teamAfter)));
        if (roleBefore != null || roleAfter != null) {
            details.put("team_role", change(roleBefore, roleAfter));
        }
        activityRecorder.record(UserActivityRecord.builder()
                .type(UserActivityType.ADMIN_ROLE_CHANGED)
                .action(action)
                .entityType("team")
                .entityId(team.toString())
                .entityTitle(teamNames.get(team))
                .details(details)
                .build());
    }

    /** Событие об учётной записи: актёр — текущий запрос, в details только непарольные поля. */
    private void recordAccountEvent(UserActivityType type, String action, User target, Map<String, Object> details) {
        activityRecorder.record(UserActivityRecord.builder()
                .type(type)
                .action(action)
                .entityType("user")
                .entityId(target.getId().toString())
                .entityTitle(target.getUsername())
                .details(details)
                .build());
    }

    /** Роли и команда учётной записи: отсутствие роли или команды — JSON null, а не строка "null". */
    private static Map<String, Object> assignmentDetails(GlobalRole globalRole, TeamRole teamRole, UUID teamId) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("global_role", globalRole == null ? null : globalRole.name());
        details.put("team_role", teamRole == null ? null : teamRole.name());
        details.put("team_id", teamId == null ? null : teamId.toString());
        return details;
    }

    private static void putChange(Map<String, Object> changes, String field, Object before, Object after) {
        if (before == null ? after != null : !before.equals(after)) {
            changes.put(field, change(before, after));
        }
    }

    /** old/new значения: отсутствие роли — настоящий JSON null, а не строка "null". */
    private static Map<String, Object> change(Object before, Object after) {
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("old", before == null ? null : String.valueOf(before));
        change.put("new", after == null ? null : String.valueOf(after));
        return change;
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
