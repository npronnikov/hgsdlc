package ru.hgd.sdlc.application.auth.initialize;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.AuthProperties;
import ru.hgd.sdlc.application.auth.UserAccountPolicy;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.team.Team;

import java.util.*;
import java.time.Instant;

@Component
@ConditionalOnProperty(prefix = "auth.initialization", name = "mode", havingValue = "seed")
@Slf4j
public class SeedUserInitializer implements ApplicationRunner {
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthProperties properties;
    private final TeamRepository teamRepository;
    private final UserAccountPolicy userAccountPolicy;

    public SeedUserInitializer(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            AuthProperties properties,
            TeamRepository teamRepository,
            UserAccountPolicy userAccountPolicy
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
        this.teamRepository = teamRepository;
        this.userAccountPolicy = userAccountPolicy;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Instant now = Instant.now();

        List<SeedUser> seeds = properties.getSeedUsers().stream()
                .map(this::toSeedUser)
                .toList();
        if (seeds.isEmpty()) {
            log.warn("No auth seed users configured (auth.seed-users is empty), skip seeding");
            return;
        }

        List<User> users = seeds.stream()
                .map(seed -> userRepository.findByUsername(seed.username())
                        .map(existing -> {
                            existing.setDisplayName(seed.displayName());
                            existing.setGlobalRole(seed.globalRole());
                            existing.setTeamRole(seed.teamRole());
                            existing.setTeamId(seed.teamId());
                            existing.setRole(seed.role());
                            existing.setRoles(seed.roles());
                            existing.setEnabled(true);
                            if (existing.getCreatedAt() == null) {
                                existing.setCreatedAt(now);
                            }
                            return existing;
                        })
                        .orElseGet(() -> User.builder()
                                .id(UUID.randomUUID())
                                .username(userAccountPolicy.normalizeUsername(seed.rawUsername()))
                                .displayName(seed.displayName())
                                .globalRole(seed.globalRole())
                                .teamRole(seed.teamRole())
                                .teamId(seed.teamId())
                                .role(seed.role())
                                .roles(seed.roles())
                                .passwordHash(passwordEncoder.encode(seed.password()))
                                .enabled(true)
                                .createdAt(now)
                                .build()))
                .toList();

        userRepository.saveAll(users);
        log.info("Seeded auth users: {}", users.stream().map(User::getUsername).toList());
    }

    private SeedUser toSeedUser(AuthProperties.SeedUser source) {
        if (source == null) {
            throw new ValidationException("auth.seed-users contains null item");
        }
        String username = normalizeUsername(source.getUsername());
        String displayName = normalizeDisplayName(source.getDisplayName(), username);
        String password = source.getPassword() == null ? "" : source.getPassword();
        if (password.isBlank()) {
            throw new ValidationException("auth.seed-users[" + username + "].password is required");
        }

        GlobalRole globalRole = parseGlobalRole(source.getGlobalRole());
        TeamRole teamRole = parseTeamRole(source.getTeamRole());
        if (globalRole == null && teamRole == null) {
            Set<Role> legacyRoles = parseRoles(source.getRoles());
            if (legacyRoles.isEmpty()) {
                Role singleRole = parseRole(source.getRole(), "auth.seed-users[" + username + "].role");
                legacyRoles = Set.of(singleRole);
            }
            globalRole = RoleAssignments.globalRole(legacyRoles);
            teamRole = resolveTeamRole(legacyRoles);
        }
        validateRoleModel(username, globalRole, teamRole);
        Team team = teamRole == null ? null : resolveDefaultTeam();
        Set<Role> roles = RoleAssignments.legacyRoles(globalRole, teamRole);
        Role primaryRole = RoleAssignments.primaryRole(roles);
        return new SeedUser(source.getUsername(), username, displayName, globalRole, teamRole,
                team == null ? null : team.getId(), primaryRole, roles, password);
    }

    private Set<Role> parseRoles(List<String> roleNames) {
        if (roleNames == null || roleNames.isEmpty()) {
            return Set.of();
        }
        Set<Role> parsed = new LinkedHashSet<>();
        for (String roleName : roleNames) {
            if (roleName == null || roleName.isBlank()) {
                continue;
            }
            parsed.add(parseRole(roleName, "auth.seed-users[].roles"));
        }
        return parsed;
    }

    private Role parseRole(String roleName, String fieldPath) {
        if (roleName == null || roleName.isBlank()) {
            throw new ValidationException(fieldPath + " is required");
        }
        try {
            String normalized = RoleAssignments.normalizeName(roleName);
            return Role.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unknown role in " + fieldPath + ": " + roleName);
        }
    }

    private GlobalRole parseGlobalRole(String rawRole) {
        if (rawRole == null || rawRole.isBlank()) {
            return null;
        }
        try {
            return GlobalRole.valueOf(rawRole.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unknown auth.seed-users[].global-role: " + rawRole);
        }
    }

    private TeamRole parseTeamRole(String rawRole) {
        if (rawRole == null || rawRole.isBlank()) {
            return null;
        }
        String normalized = RoleAssignments.normalizeName(rawRole);
        try {
            return TeamRole.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unknown auth.seed-users[].team-role: " + rawRole);
        }
    }

    private TeamRole resolveTeamRole(Set<Role> roles) {
        Set<TeamRole> teamRoles = RoleAssignments.teamRoles(roles);
        if (teamRoles.size() > 1) {
            throw new ValidationException("Exactly one seed team role is allowed");
        }
        return teamRoles.stream().findFirst().orElse(null);
    }

    private void validateRoleModel(String username, GlobalRole globalRole, TeamRole teamRole) {
        if (globalRole != null && teamRole != null) {
            throw new ValidationException("auth.seed-users[" + username + "] cannot define both global_role and team_role");
        }
        if (globalRole == null && teamRole == null) {
            throw new ValidationException("auth.seed-users[" + username + "] must define either global_role or team_role");
        }
    }

    private Team resolveDefaultTeam() {
        return teamRepository.findDefaultTeam()
                .orElseThrow(() -> new NotFoundException("Default team not found"));
    }

    private String normalizeUsername(String username) {
        if (username == null || username.isBlank()) {
            throw new ValidationException("auth.seed-users[].username is required");
        }
        return username.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeDisplayName(String displayName, String username) {
        if (displayName == null || displayName.isBlank()) {
            return username;
        }
        return displayName.trim();
    }

    private record SeedUser(
            String rawUsername,
            String username,
            String displayName,
            GlobalRole globalRole,
            TeamRole teamRole,
            UUID teamId,
            Role role,
            Set<Role> roles,
            String password
    ) {}
}
