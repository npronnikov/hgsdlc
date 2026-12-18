package ru.hgd.sdlc.application.authz;

import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Identity-owned actor and RBAC policy, independent of protected resource persistence. */
public final class IdentityAuthorization {
    private IdentityAuthorization() {}

    public static void requireUsersManage(User user) {
        requireGlobalRole(user, GlobalRole.ADMIN, "User management requires admin access");
    }

    public static void requirePlatformOperator(User user, String message) {
        if (!isPlatformOperator(user)) {
            throw new ForbiddenException(message);
        }
    }

    public static void requireSettingsView(User user) {
        requireAuthenticated(user, "Authentication is required to view settings");
    }

    public static void requireSettingsEdit(User user) {
        requirePlatformOperator(user, "Only ADMIN and FLOW_CONFIGURATOR can edit settings");
    }

    public static void requireMcpSettingsEdit(User user) {
        requireGlobalRole(user, GlobalRole.ADMIN, "MCP settings require admin access");
    }

    public static void requireLogsView(User user) {
        requirePlatformOperator(user, "Application logs require platform operator access");
    }

    public static void requireCatalogEdit(User user) {
        requirePlatformOperator(user, "Only ADMIN and FLOW_CONFIGURATOR can edit catalog");
    }

    public static void requireCatalogView(User user) {
        requireAuthenticated(user, "Authentication is required to view catalog");
    }

    public static void requireCatalogPublish(User user) {
        requirePlatformOperator(user, "Only ADMIN and FLOW_CONFIGURATOR can publish catalog");
    }

    public static void requirePublicationAccess(User user) {
        requirePlatformOperator(user, "Publication queue is available only to platform operators");
    }

    public static boolean isPlatformOperator(User user) {
        return isActive(user) && (user.hasGlobalRole(GlobalRole.ADMIN) || user.hasGlobalRole(GlobalRole.FLOW_CONFIGURATOR));
    }

    public static boolean canViewAnalytics(User user) {
        return isActive(user) && (isPlatformOperator(user) || user.isTeamUser());
    }

    public static boolean canViewAppLogs(User user) {
        return isPlatformOperator(user);
    }

    public static Map<String, Boolean> permissions(User user) {
        boolean active = isActive(user);
        boolean operator = isPlatformOperator(user);
        boolean admin = active && user.hasGlobalRole(GlobalRole.ADMIN);
        boolean scoped = operator || (active && user.isTeamUser() && user.getTeamId() != null);
        Map<String, Boolean> result = new LinkedHashMap<>();
        result.put("catalog_view", active);
        result.put("catalog_edit", operator);
        result.put("publication_view", operator);
        result.put("settings_edit", operator);
        result.put("mcp_settings_edit", admin);
        result.put("users_manage", admin);
        result.put("product_launch", canUseProductLaunch(user));
        result.put("run_console", canUseRunConsole(user));
        result.put("run_list", scoped);
        result.put("benchmark", operator);
        result.put("project_create", scoped);
        result.put("project_settings_edit", scoped && !user.hasTeamRole(TeamRole.PRODUCT_OWNER));
        result.put("project_team_assign", operator);
        result.put("cross_team_view", operator);
        result.put("flow_debug", operator);
        return Map.copyOf(result);
    }

    public static boolean canUseProductLaunch(User user) {
        return isPlatformOperator(user) || (isActive(user) && user.getTeamId() != null
                && user.hasTeamRole(TeamRole.PRODUCT_OWNER));
    }

    public static boolean canUseRunConsole(User user) {
        return isPlatformOperator(user) || (isActive(user) && user.getTeamId() != null
                && hasTeamMemberCapabilities(user));
    }

    private static boolean isActive(User user) {
        return user != null && user.isEnabled();
    }

    public static UUID requireTeamId(User user) {
        requireAuthenticated(user, "Authentication is required");
        if (!user.isTeamUser() || user.getTeamId() == null) {
            throw new ForbiddenException("Actor is not assigned to a team");
        }
        return user.getTeamId();
    }

    public static void requireAuthenticated(User user, String message) {
        if (!isActive(user)) {
            throw new ForbiddenException(message);
        }
    }

    private static void requireGlobalRole(User user, GlobalRole role, String message) {
        if (!isActive(user) || !user.hasGlobalRole(role)) {
            throw new ForbiddenException(message);
        }
    }

    public static boolean hasTeamMemberCapabilities(User user) {
        return user != null && user.getTeamRole() != null
                && ru.hgd.sdlc.domain.auth.RoleAssignments.TEAM_MEMBER_ROLES.contains(user.getTeamRole());
    }
}
