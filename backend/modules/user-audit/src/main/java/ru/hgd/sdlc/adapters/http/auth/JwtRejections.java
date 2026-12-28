package ru.hgd.sdlc.adapters.http.auth;

import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidationException;

/**
 * Отказ декодера токена внешнего провайдера — причиной журнала. Фильтр токенов передаёт исключение декодера
 * как есть; причина для события выбирается здесь, в модуле журнала.
 */
public final class JwtRejections {

    private JwtRejections() {
    }

    /** Причина отказа по исключению декодера; нераспознанная — тоже отказ, с постоянным текстом. */
    public static JwtRejection of(JwtException failure) {
        if (failure instanceof JwtValidationException validation) {
            // проверяющие идут в порядке настройки: срок, издатель, аудитория, время жизни — первый и называет причину
            for (var error : validation.getErrors()) {
                JwtRejection rejection = JwtRejection.byDescription(error.getDescription());
                if (rejection != null) {
                    return rejection;
                }
            }
        }
        JwtRejection rejection = JwtRejection.byDescription(failure.getMessage());
        return rejection != null ? rejection : new JwtRejection(JwtRejection.INVALID_TOKEN, "Provider token rejected");
    }
}
