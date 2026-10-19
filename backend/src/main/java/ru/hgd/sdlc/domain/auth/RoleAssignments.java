package ru.hgd.sdlc.domain.auth;

import java.util.Collection;
import java.util.EnumSet;
import java.util.Set;
import java.util.List;
import java.util.Locale;

/** Canonical gate defaults and conversion of legacy persisted roles. */
public final class RoleAssignments {
    public static final TeamRole DEFAULT_APPROVAL_ASSIGNEE = TeamRole.TEAM_MEMBER;
    public static final List<String> DEFAULT_INPUT_ROLES = List.of(TeamRole.TEAM_MEMBER.name());
    private RoleAssignments() {}

    public static String normalizeName(String value) {
        String name = value.trim().toUpperCase(Locale.ROOT);
        return Role.TECH_APPROVER.name().equals(name) ? Role.TEAM_MEMBER.name() : name;
    }

    public static Role normalize(Role role) {
        return role == Role.TECH_APPROVER ? Role.TEAM_MEMBER : role;
    }

    public static Set<Role> normalize(Collection<Role> roles) {
        EnumSet<Role> result = EnumSet.noneOf(Role.class);
        roles.stream().filter(java.util.Objects::nonNull).map(RoleAssignments::normalize).forEach(result::add);
        return result;
    }

    public static GlobalRole globalRole(Set<Role> roles) {
        for (GlobalRole candidate : GlobalRole.values()) {
            if (roles.contains(Role.valueOf(candidate.name()))) {
                return candidate;
            }
        }
        return null;
    }

    public static Set<TeamRole> teamRoles(Set<Role> roles) {
        Set<Role> normalized = normalize(roles);
        EnumSet<TeamRole> result = EnumSet.noneOf(TeamRole.class);
        for (TeamRole candidate : TeamRole.values()) {
            if (normalized.contains(Role.valueOf(candidate.name()))) {
                result.add(candidate);
            }
        }
        return result;
    }

    public static Set<Role> legacyRoles(GlobalRole globalRole, TeamRole teamRole) {
        EnumSet<Role> result = EnumSet.noneOf(Role.class);
        if (globalRole != null) {
            result.add(Role.valueOf(globalRole.name()));
        }
        if (teamRole != null) {
            result.add(Role.valueOf(teamRole.name()));
        }
        return result;
    }

    public static Role primaryRole(Set<Role> roles) {
        return roles.contains(Role.ADMIN) ? Role.ADMIN
                : roles.stream().findFirst().orElse(Role.FLOW_CONFIGURATOR);
    }
}
