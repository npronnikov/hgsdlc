package ru.hgd.sdlc.adapters.rest.idempotency;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import ru.hgd.sdlc.domain.shared.ValidationException;

public class IdempotencyInterceptor implements HandlerInterceptor {
    static final String ATTRIBUTE_KEY = IdempotencyInterceptor.class.getName() + ".key";
    static final String ATTRIBUTE_SCOPE = IdempotencyInterceptor.class.getName() + ".scope";
    private static final long MAX_CONTENT_LENGTH_BYTES = 32L * 1024 * 1024;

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

        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof ApiKeyPrincipal apiKey) {
            UUID operation;
            try {
                operation = UUID.fromString(idempotencyKey);
            } catch (IllegalArgumentException invalid) {
                throw new ValidationException("Idempotency-Key must be a UUID");
            }
            if (!operation.toString().equalsIgnoreCase(idempotencyKey)) {
                throw new ValidationException("Idempotency-Key must be a UUID");
            }
            idempotencyKey = apiKey.apiKey().getId() + "/" + operation;
        }
        request.setAttribute(ATTRIBUTE_KEY, idempotencyKey);
        request.setAttribute(ATTRIBUTE_SCOPE, idempotent.scope());
        return true;
    }
}
