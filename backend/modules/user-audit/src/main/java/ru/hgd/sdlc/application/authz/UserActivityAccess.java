package ru.hgd.sdlc.application.authz;

import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

/**
 — тот же {@link ForbiddenException}, что и у прочих проверок роли: с текстом и ролью,
 * которой не хватило.
 */
public final class UserActivityAccess {

    private UserActivityAccess() {
    }

    /** Переключатели и сроки хранения журнала меняет только администратор. */
    public static void requireSettingsManage(User user) {
        requireAdmin(user, "User activity settings require admin access");
    }

    /** Активная учётная запись с глобальной ролью администратора; иначе — отказ, называющий эту роль. */
    private static void requireAdmin(User user, String message) {
        if (!isActive(user) || !user.hasGlobalRole(GlobalRole.ADMIN)) {
            throw new ForbiddenException(message, GlobalRole.ADMIN.name());
        }
    }

    private static boolean isActive(User user) {
        return user != null && user.isEnabled();
    }
}
