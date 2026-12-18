package ru.hgd.sdlc.adapters.rest.idempotency;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import ru.hgd.sdlc.adapters.http.auth.ApiKeyAuthFilter.ApiKeyPrincipal;
import ru.hgd.sdlc.application.execution.service.OwnedRunAdmission;
import ru.hgd.sdlc.application.idempotency.IdempotencyService;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.User;

import java.util.LinkedHashMap;
import java.util.Map;

@Aspect
public class IdempotencyAspect {
    private static final String DELEGATED_RECEIPT = IdempotencyAspect.class.getName() + ".delegatedReceipt";

    private final IdempotencyService idempotencyService;
    private final ObjectProvider<OwnedRunAdmission> ownedRuns;

    public IdempotencyAspect(IdempotencyService idempotencyService, ObjectProvider<OwnedRunAdmission> ownedRuns) {
        this.idempotencyService = idempotencyService;
        this.ownedRuns = ownedRuns;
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

        if (idempotent.runCreation() && ownedRuns.getIfAvailable() != null) {
            attributes.getRequest().setAttribute(DELEGATED_RECEIPT,
                    new DelegatedReceipt(idempotencyKey, scope, requestHash));
            try {
                return joinPoint.proceed();
            } finally {
                attributes.getRequest().removeAttribute(DELEGATED_RECEIPT);
            }
        }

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

    public static <T> OperationGateway.Request<T> delegatedRequest(Class<T> responseType) {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                && attributes.getRequest().getAttribute(DELEGATED_RECEIPT) instanceof DelegatedReceipt receipt) {
            return new OperationGateway.Request<>(receipt.key(), receipt.scope(), receipt.hash(), responseType);
        }
        return null;
    }

    private record DelegatedReceipt(String key, String scope, String hash) {}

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
