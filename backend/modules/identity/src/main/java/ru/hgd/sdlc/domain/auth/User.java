package ru.hgd.sdlc.domain.auth;

import lombok.*;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class User {
    private UUID id;

    private String username;

    private String displayName;

    private GlobalRole globalRole;

    private TeamRole teamRole;

    private UUID teamId;

    private Role role;

    @Builder.Default
    private Set<Role> roles = new HashSet<>();

    // Nullable: JIT-пользователи OIDC входят только по токену IdP, без пароля
    private String passwordHash;

    private boolean enabled;

    private Instant createdAt;

    public void setRoles(Set<Role> roles) {
        this.roles = roles == null ? new HashSet<>() : new HashSet<>(roles);
    }

    public Set<Role> getEffectiveRoles() {
        if (globalRole != null || teamRole != null) {
            return Collections.unmodifiableSet(RoleAssignments.legacyRoles(globalRole, teamRole));
        }
        if (roles != null && !roles.isEmpty()) {
            return Collections.unmodifiableSet(RoleAssignments.normalize(roles));
        }
        if (role != null) {
            return Set.of(RoleAssignments.normalize(role));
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
        String normalized = RoleAssignments.normalizeName(roleName);
        return getEffectiveRoles().stream()
                .map((roleValue) -> RoleAssignments.normalizeName(roleValue.name()))
                .anyMatch(normalized::equals);
    }

    public boolean hasAnyRoleName(Collection<String> roleNames) {
        if (roleNames == null || roleNames.isEmpty()) {
            return false;
        }
        Set<String> normalized = roleNames.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(RoleAssignments::normalizeName)
                .collect(Collectors.toSet());
        if (normalized.isEmpty()) {
            return false;
        }
        return getEffectiveRoles().stream()
                .map((roleValue) -> RoleAssignments.normalizeName(roleValue.name()))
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

}
