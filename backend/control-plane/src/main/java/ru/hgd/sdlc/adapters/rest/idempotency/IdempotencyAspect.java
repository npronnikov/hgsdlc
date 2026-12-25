package ru.hgd.sdlc.adapters.rest.idempotency;

import org.aspectj.lang.ProceedingJoinPoint;
import org.springframework.beans.factory.ObjectProvider;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import ru.hgd.sdlc.application.idempotency.IdempotencyService;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Aspect
public class IdempotencyAspect {
    private static final String DELEGATED_RECEIPT = IdempotencyAspect.class.getName() + ".delegatedReceipt";
    /** Признак на запросе: на ключ команды уже есть сохранённый ответ, шлюз вернёт его без выполнения. */
    static final String ATTRIBUTE_REPLAYED = IdempotencyInterceptor.class.getName() + ".replayed";

    private final IdempotencyService idempotencyService;
    /** Хранилище квитанций может отсутствовать в усечённых контекстах: тогда повтор остаётся непомеченным. */
    private final ObjectProvider<IdempotencyRepository> receipts;

    public IdempotencyAspect(IdempotencyService idempotencyService, ObjectProvider<IdempotencyRepository> receipts) {
        this.idempotencyService = idempotencyService;
        this.receipts = receipts;
    }

    /** Команда этого запроса — повтор: ответ на её ключ уже был сохранён ранее. */
    public static boolean replayed(HttpServletRequest request) {
        return request.getAttribute(ATTRIBUTE_REPLAYED) == Boolean.TRUE;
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

        var authentication = SecurityContextHolder.getContext().getAuthentication();
        Object principal = authentication == null ? null : authentication.getPrincipal();
        DelegatedReceipt receipt;
        if (principal instanceof User user && user.getId() != null) {
            receipt = new DelegatedReceipt(idempotencyKey, scope, requestHash, user.getId(), user.getCreatedAt());
        } else if (principal instanceof ApiKeyPrincipal) {
            receipt = new DelegatedReceipt(idempotencyKey, scope, requestHash, null, null);
        } else {
            throw new ForbiddenException("Authentication with an account UUID or API key is required");
        }
        attributes.getRequest().setAttribute(DELEGATED_RECEIPT, receipt);
        markReplayed(attributes.getRequest(), receipt);
        try {
            return joinPoint.proceed();
        } finally {
            attributes.getRequest().removeAttribute(DELEGATED_RECEIPT);
        }
    }

    /** Тот же ключ, та же область, то же тело и тот же актёр с завершённой квитанцией: повтор очевиден до команды. */
    private void markReplayed(HttpServletRequest request, DelegatedReceipt receipt) {
        IdempotencyRepository store = receipts.getIfAvailable();
        if (receipt.actorUserId() == null || store == null) {
            return;
        }
        try {
            store.findByIdempotencyKeyAndScope(receipt.key(), receipt.scope()).ifPresent(record -> {
                boolean sameRequest = receipt.hash().equals(record.getRequestHash())
                        && receipt.actorUserId().equals(record.getActorUserId());
                if (sameRequest && record.getCompletedAt() != null) {
                    request.setAttribute(ATTRIBUTE_REPLAYED, Boolean.TRUE);
                }
            });
        } catch (RuntimeException storeFailure) {
            // хранилище квитанций недоступно: шлюз решит сам, повтор остаётся непомеченным
        }
    }

    public static <T> OperationGateway.Request<T> delegatedRequest(Class<T> responseType) {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                && attributes.getRequest().getAttribute(DELEGATED_RECEIPT) instanceof DelegatedReceipt receipt) {
            if (receipt.actorUserId() != null) {
                return OperationGateway.Request.userHttp(receipt.key(), receipt.scope(), receipt.hash(), responseType,
                        receipt.actorUserId(), receipt.actorCreatedAt());
            }
            return new OperationGateway.Request<>(receipt.key(), receipt.scope(), receipt.hash(), responseType);
        }
        throw new IllegalStateException("Command requires an idempotency receipt");
    }

    private record DelegatedReceipt(String key, String scope, String hash, UUID actorUserId, Instant actorCreatedAt) {}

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
