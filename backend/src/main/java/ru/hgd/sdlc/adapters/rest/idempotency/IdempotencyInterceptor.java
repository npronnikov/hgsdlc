package ru.hgd.sdlc.adapters.rest.idempotency;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.HandlerInterceptor;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;

import java.util.List;
import java.util.Map;

@Component
public class IdempotencyInterceptor implements HandlerInterceptor {
    static final String ATTRIBUTE_KEY = IdempotencyInterceptor.class.getName() + ".key";
    static final String ATTRIBUTE_SCOPE = IdempotencyInterceptor.class.getName() + ".scope";
    private static final long MAX_CONTENT_LENGTH_BYTES = 32L * 1024 * 1024;
    /** V11: idempotency_keys.idempotency_key — VARCHAR(128). */
    static final int MAX_KEY_LENGTH = 128;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }

        Idempotent idempotent = handlerMethod.getMethodAnnotation(Idempotent.class);
        if (idempotent == null) {
            return true;
        }

        if (request.getContentLengthLong() > MAX_CONTENT_LENGTH_BYTES) {
            // 413 вместо 400: размер — транспортное ограничение, а не нарушение схемы
            throw new MaxUploadSizeExceededException(MAX_CONTENT_LENGTH_BYTES);
        }

        String idempotencyKey = request.getHeader("Idempotency-Key");
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ValidationException("Idempotency-Key is required");
        }
        // V11: длина ключа проверяется до reservation (колонка VARCHAR(128))
        if (idempotencyKey.length() > MAX_KEY_LENGTH) {
            throw ValidationException.ofViolations(List.of(new ValidationViolation(
                    ViolationCodes.MAX_LENGTH, ValidationViolation.Location.HEADER, "/Idempotency-Key",
                    "Idempotency-Key must be at most " + MAX_KEY_LENGTH + " characters",
                    Map.of("max", MAX_KEY_LENGTH, "unit", "characters"))), false);
        }

        request.setAttribute(ATTRIBUTE_KEY, idempotencyKey);
        request.setAttribute(ATTRIBUTE_SCOPE, idempotent.scope());
        return true;
    }
}
