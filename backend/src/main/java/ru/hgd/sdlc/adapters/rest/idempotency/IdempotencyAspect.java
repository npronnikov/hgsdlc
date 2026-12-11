package ru.hgd.sdlc.adapters.rest.idempotency;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import ru.hgd.sdlc.adapters.rest.auth.ApiKeyAuthFilter.ApiKeyPrincipal;
import ru.hgd.sdlc.application.idempotency.IdempotencyService;
import ru.hgd.sdlc.domain.auth.User;

import java.util.LinkedHashMap;
import java.util.Map;

@Aspect
@Component
public class IdempotencyAspect {
    private final IdempotencyService idempotencyService;

    public IdempotencyAspect(IdempotencyService idempotencyService) {
        this.idempotencyService = idempotencyService;
    }

    @Around("@annotation(idempotent)")
    public Object around(ProceedingJoinPoint joinPoint, Idempotent idempotent) throws Throwable {
        ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attributes == null) {
            return joinPoint.proceed();
        }

        String idempotencyKey = (String) attributes.getRequest().getAttribute(IdempotencyInterceptor.ATTRIBUTE_KEY);
        String scope = (String) attributes.getRequest().getAttribute(IdempotencyInterceptor.ATTRIBUTE_SCOPE);
        if (scope == null || scope.isBlank()) {
            scope = idempotent.scope();
        }

        Map<String, Object> payload = buildPayload(attributes, joinPoint.getArgs());
        String requestHash = idempotencyService.hashPayload(payload);

        @SuppressWarnings("unchecked")
        Class<Object> responseType = (Class<Object>) ((MethodSignature) joinPoint.getSignature()).getReturnType();

        return idempotencyService.execute(
                idempotencyKey,
                scope,
                requestHash,
                responseType,
                () -> proceed(joinPoint),
                () -> markReplay(attributes)
        );
    }

    private Object proceed(ProceedingJoinPoint joinPoint) {
        try {
            return joinPoint.proceed();
        } catch (RuntimeException | Error ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void markReplay(ServletRequestAttributes attributes) {
        IdempotencyInterceptor.markReplay(attributes.getRequest());
    }

    private Map<String, Object> buildPayload(ServletRequestAttributes attributes, Object[] args) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("method", attributes.getRequest().getMethod());
        payload.put("path", attributes.getRequest().getRequestURI());
        payload.put("query", attributes.getRequest().getQueryString());

        Map<String, Object> argPayload = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            Object arg = args[i];
            if (arg instanceof User user) {
                argPayload.put("arg_" + i, user.getUsername());
            } else if (arg instanceof ApiKeyPrincipal apiKeyPrincipal) {
                argPayload.put("arg_" + i, apiKeyPrincipal.apiKey().getId().toString());
            } else {
                argPayload.put("arg_" + i, arg);
            }
        }
        payload.put("args", argPayload);
        return payload;
    }
}
