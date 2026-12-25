package ru.hgd.sdlc.application.useractivity.service;

import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.UUID;

/**
 * Фабрика события выхода ({@link AuthActivity#LOGOUT}): закрыта сессия — она и есть сущность события,
 * по ней выход связывается со строкой входа этой же сессии.
 */
public final class LogoutActivity {

    private LogoutActivity() {
    }

    /** Сессия закрыта выходом пользователя. */
    public static UserActivityRecord closed(String username, String displayName, UUID sessionId) {
        return UserActivityRecord.builder()
                .type(UserActivityType.LOGOUT)
                .action(AuthActivity.LOGOUT)
                .userId(username)
                .displayName(displayName)
                .entityType("auth_session")
                .entityId(sessionId.toString())
                .build();
    }
}
