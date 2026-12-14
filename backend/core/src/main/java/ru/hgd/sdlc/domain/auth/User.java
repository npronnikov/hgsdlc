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
    @Column(length = 64)
    private Role role;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "user_roles", joinColumns = @JoinColumn(name = "user_id"))
    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 64)
    @Builder.Default
    private Set<Role> roles = new HashSet<>();

    // Nullable: JIT-пользователи OIDC входят только по токену IdP, без пароля
    @Column(length = 255)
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
