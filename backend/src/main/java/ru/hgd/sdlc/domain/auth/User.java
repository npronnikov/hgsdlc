package ru.hgd.sdlc.domain.auth;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "users")
public class User {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(nullable = false, unique = true, length = 128)
    private String username;

    @Column(nullable = false, length = 255)
    private String displayName;

    @Enumerated(EnumType.STRING)
    @Column(name = "global_role", length = 64)
    private GlobalRole globalRole;

    @Enumerated(EnumType.STRING)
    @Column(name = "team_role", length = 64)
    private TeamRole teamRole;

    @Column(name = "team_id")
    private UUID teamId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 64)
    private Role role;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "user_roles", joinColumns = @JoinColumn(name = "user_id"))
    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 64)
    @Builder.Default
    private Set<Role> roles = new HashSet<>();

    @Column(nullable = false, length = 255)
    private String passwordHash;

    @Column(nullable = false)
    private boolean enabled;

    @Column(nullable = false)
    private Instant createdAt;

    public void setRoles(Set<Role> roles) {
        this.roles = roles == null ? new HashSet<>() : new HashSet<>(roles);
    }

    public Set<Role> getEffectiveRoles() {
        if (globalRole != null || teamRole != null) {
            return Collections.unmodifiableSet(resolveRolesFromRoleModel());
        }
        if (roles != null && !roles.isEmpty()) {
            return Collections.unmodifiableSet(normalizeLegacyRoles(roles));
        }
        if (role != null) {
            return Set.of(normalizeLegacyRole(role));
        }
        return Set.of();
    }

    public boolean hasRole(Role roleToCheck) {
        return roleToCheck != null && getEffectiveRoles().contains(roleToCheck);
    }

    public boolean hasAnyRole(Role... rolesToCheck) {
        if (rolesToCheck == null || rolesToCheck.length == 0) {
            return false;
        }
        for (Role roleToCheck : rolesToCheck) {
            if (hasRole(roleToCheck)) {
                return true;
            }
        }
        return false;
    }

    public boolean hasRoleName(String roleName) {
        if (roleName == null || roleName.isBlank()) {
            return false;
        }
        String normalized = normalizeRoleName(roleName);
        return getEffectiveRoles().stream()
                .map((roleValue) -> normalizeRoleName(roleValue.name()))
                .anyMatch(normalized::equals);
    }

    public boolean hasAnyRoleName(Collection<String> roleNames) {
        if (roleNames == null || roleNames.isEmpty()) {
            return false;
        }
        Set<String> normalized = roleNames.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(User::normalizeRoleName)
                .collect(Collectors.toSet());
        if (normalized.isEmpty()) {
            return false;
        }
        return getEffectiveRoles().stream()
                .map((roleValue) -> normalizeRoleName(roleValue.name()))
                .anyMatch(normalized::contains);
    }

    public boolean isGlobalUser() {
        return globalRole != null;
    }

    public boolean isTeamUser() {
        return teamRole != null;
    }

    public boolean hasGlobalRole(GlobalRole roleToCheck) {
        return roleToCheck != null && roleToCheck == globalRole;
    }

    public boolean hasTeamRole(TeamRole roleToCheck) {
        return roleToCheck != null && roleToCheck == teamRole;
    }

    public boolean belongsToTeam(UUID candidateTeamId) {
        return candidateTeamId != null && candidateTeamId.equals(teamId);
    }

    private Set<Role> resolveRolesFromRoleModel() {
        EnumSet<Role> resolved = EnumSet.noneOf(Role.class);
        if (globalRole == GlobalRole.ADMIN) {
            resolved.add(Role.ADMIN);
        }
        if (globalRole == GlobalRole.FLOW_CONFIGURATOR) {
            resolved.add(Role.FLOW_CONFIGURATOR);
        }
        if (teamRole == TeamRole.PRODUCT_OWNER) {
            resolved.add(Role.PRODUCT_OWNER);
        }
        if (teamRole == TeamRole.TEAM_MEMBER) {
            resolved.add(Role.TEAM_MEMBER);
        }
        return resolved;
    }

    private static Set<Role> normalizeLegacyRoles(Collection<Role> source) {
        EnumSet<Role> normalized = EnumSet.noneOf(Role.class);
        for (Role value : source) {
            if (value != null) {
                normalized.add(normalizeLegacyRole(value));
            }
        }
        return normalized;
    }

    private static Role normalizeLegacyRole(Role value) {
        if (value == Role.TECH_APPROVER) {
            return Role.TEAM_MEMBER;
        }
        return value;
    }

    private static String normalizeRoleName(String value) {
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (Role.TECH_APPROVER.name().equals(normalized)) {
            return Role.TEAM_MEMBER.name();
        }
        return normalized;
    }
}
