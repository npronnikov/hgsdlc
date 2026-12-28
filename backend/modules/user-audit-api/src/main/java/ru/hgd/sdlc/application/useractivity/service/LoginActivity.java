package ru.hgd.sdlc.application.useractivity.service;

import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Фабрика события отклонённого входа по паролю ({@link AuthActivity#LOGIN}). Пароля в аргументах нет
 * и быть не может: введённый логин приходит уже в том виде, в каком его хранит журнал
 * ({@link AttemptedLogin#journalForm}).
 */
public final class LoginActivity {

    private LoginActivity() {
    }

    /**
     * Вход отклонён. Пароля в событии нет — только логин, который пытались предъявить (не целиком,
     * если он не называет учётную запись), и причина.
     *
     * @param attemptedLogin введённый логин в том виде, в каком его хранит журнал — {@link AttemptedLogin#journalForm}
     * @param reason         стабильный код причины отказа
     */
    public static UserActivityRecord failed(String attemptedLogin, String reason) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("reason", reason);
        details.put("attempted_username", String.valueOf(attemptedLogin == null ? "" : attemptedLogin.strip()));
        return UserActivityRecord.builder()
                .type(UserActivityType.LOGIN_FAILED)
                .action(AuthActivity.LOGIN)
                .userId(attemptedLogin)
                .result(ActivityResult.DENIED)
                .errorCode(reason)
                .details(details)
                .build();
    }
}
