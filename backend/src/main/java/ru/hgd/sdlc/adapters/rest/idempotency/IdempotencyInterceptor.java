package ru.hgd.sdlc.adapters.rest.idempotency;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import ru.hgd.sdlc.domain.shared.ValidationException;

@Component
public class IdempotencyInterceptor implements HandlerInterceptor {
    static final String ATTRIBUTE_KEY = IdempotencyInterceptor.class.getName() + ".key";
    static final String ATTRIBUTE_SCOPE = IdempotencyInterceptor.class.getName() + ".scope";
    private static final String ATTRIBUTE_REPLAY = IdempotencyInterceptor.class.getName() + ".replay";
    private static final long MAX_CONTENT_LENGTH_BYTES = 32L * 1024 * 1024;

    /** Запрос-повтор вернул сохранённый ответ: бизнес-операция в этом запросе не выполнялась. */
    public static boolean isReplay(HttpServletRequest request) {
        return request.getAttribute(ATTRIBUTE_REPLAY) == Boolean.TRUE;
    }

    static void markReplay(HttpServletRequest request) {
        request.setAttribute(ATTRIBUTE_REPLAY, Boolean.TRUE);
    }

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
            throw new ValidationException("request body too large");
        }

        String idempotencyKey = request.getHeader("Idempotency-Key");
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ValidationException("Idempotency-Key is required");
        }

        request.setAttribute(ATTRIBUTE_KEY, idempotencyKey);
        request.setAttribute(ATTRIBUTE_SCOPE, idempotent.scope());
        return true;
    }
}
