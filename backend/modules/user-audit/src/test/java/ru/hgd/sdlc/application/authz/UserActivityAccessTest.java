package ru.hgd.sdlc.application.authz;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Журнал действий настраивает только администратор: аудитор его читает, участник команды
 * к управлению журналом отношения не имеет. Отказ называет роль, которой не хватило.
 */
class UserActivityAccessTest {

    private static final String SETTINGS_MESSAGE = "User activity settings require admin access";

    @Test
    void administratorManagesTheJournal() {
        User admin = user(GlobalRole.ADMIN, true);

        assertDoesNotThrow(() -> UserActivityAccess.requireSettingsManage(admin));
    }

    // аудитор журнал читает, но не настраивает
    @Test
    void auditorIsDenied() {
        assertDenied(() -> UserActivityAccess.requireSettingsManage(user(GlobalRole.AUDITOR, true)), SETTINGS_MESSAGE);
    }

    @Test
    void configuratorIsDenied() {
        assertDenied(() -> UserActivityAccess.requireSettingsManage(user(GlobalRole.FLOW_CONFIGURATOR, true)), SETTINGS_MESSAGE);
    }

    // командная роль — не глобальная: участник команды журналом не управляет
    @Test
    void teamMemberIsDenied() {
        User member = User.builder().id(UUID.randomUUID()).username("member").teamRole(TeamRole.PRODUCT_OWNER)
                .teamId(UUID.randomUUID()).enabled(true).build();

        assertDenied(() -> UserActivityAccess.requireSettingsManage(member), SETTINGS_MESSAGE);
    }

    // без роли, без учётной записи и с заблокированной учётной записью — тот же отказ, что и у не администратора
    @Test
    void accountWithoutActiveAdministratorRoleIsDenied() {
        for (User denied : new User[] {user(null, true), user(GlobalRole.ADMIN, false), null}) {
            assertDenied(() -> UserActivityAccess.requireSettingsManage(denied), SETTINGS_MESSAGE);
        }
    }

    /** Отказ доступа с текстом проверки и ролью, которой не хватило: по ней отказ записывается в журнал. */
    private static void assertDenied(Runnable check, String message) {
        ForbiddenException denied = assertThrows(ForbiddenException.class, check::run);
        assertThat(denied.getMessage()).isEqualTo(message);
        assertThat(denied.getRequiredRole()).isEqualTo("ADMIN");
    }

    private static User user(GlobalRole globalRole, boolean enabled) {
        return User.builder().id(UUID.randomUUID()).username("user").displayName("User")
                .globalRole(globalRole).enabled(enabled).build();
    }
}
