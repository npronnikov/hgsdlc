package ru.hgd.sdlc.adapters.http.useractivity;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.ActivityActor;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.adapters.http.auth.AuthenticationTrace;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Optional;
import java.util.UUID;

/**
 * Контекст текущего HTTP-запроса для журнала действий. Идентификатор запроса
 * генерируется один раз и переиспользуется всеми событиями этого запроса.
 * <p>
 * IP берётся из соединения с бэкендом; для доверенных обратных прокси
 * ({@code audit.user-activity.trusted-proxies}) — из X-Forwarded-For, см.
 * {@link ClientAddressResolver}. Заголовок от всех остальных адресов игнорируется:
 * его может подделать сам клиент.
 */
@Component
public class ServletRequestContextAdapter implements ActivityRequestContextPort {

    static final String REQUEST_ID_ATTRIBUTE = ServletRequestContextAdapter.class.getName() + ".requestId";
    /** Запрос-повтор вернул сохранённый ответ: бизнес-операция в этом запросе не выполнялась. */
    private static final String REPLAY_ATTRIBUTE = ServletRequestContextAdapter.class.getName() + ".replay";
    /** Заголовок ответа с идентификатором запроса — тот же идентификатор стоит в событиях журнала. */
    public static final String REQUEST_ID_HEADER = "X-Request-Id";
    private static final String NO_EFFECT_ATTRIBUTE = ServletRequestContextAdapter.class.getName() + ".noEffect";
    /** Неудачный исход запроса записан службой: перехватчик его не повторяет. */
    private static final String FAILURE_RECORDED_ATTRIBUTE = ServletRequestContextAdapter.class.getName() + ".failureRecorded";

    private final ClientAddressResolver clientAddressResolver;

    @Autowired
    public ServletRequestContextAdapter(ObjectProvider<AuditUserActivityProperties> properties) {
        this(properties.getIfAvailable(AuditUserActivityProperties::new));
    }

    public ServletRequestContextAdapter(AuditUserActivityProperties properties) {
        this.clientAddressResolver = new ClientAddressResolver(properties.getTrustedProxies());
    }

    @Override
    public Optional<ActivityRequestContext> current() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes servletAttributes) {
            return Optional.of(of(servletAttributes.getRequest(), null));
        }
        return Optional.empty();
    }

    @Override
    public Optional<ActivityActor> currentActor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof User user) {
            return Optional.of(new ActivityActor(user.getUsername(), user.getDisplayName()));
        }
        return Optional.empty();
    }

    @Override
    public void markReplayed() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes servlet) {
            markReplay(servlet.getRequest());
        }
    }

    @Override
    public void markNoEffect(String errorCode, String errorMessage) {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes servlet) {
            servlet.getRequest().setAttribute(NO_EFFECT_ATTRIBUTE, new NoEffect(errorCode, errorMessage));
        }
    }

    @Override
    public void markFailureRecorded() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes servlet) {
            servlet.getRequest().setAttribute(FAILURE_RECORDED_ATTRIBUTE, Boolean.TRUE);
        }
    }

    /** Служба уже записала неудачный исход этого запроса. */
    public static boolean failureRecorded(HttpServletRequest request) {
        return request.getAttribute(FAILURE_RECORDED_ATTRIBUTE) == Boolean.TRUE;
    }

    /** Успешный запрос ничего не изменил: код и текст оставила служба, которой известен исход; иначе null. */
    public static NoEffect noEffect(HttpServletRequest request) {
        return request.getAttribute(NO_EFFECT_ATTRIBUTE) instanceof NoEffect noEffect ? noEffect : null;
    }

    public static boolean isReplay(HttpServletRequest request) {
        return request.getAttribute(REPLAY_ATTRIBUTE) == Boolean.TRUE;
    }

    public static void markReplay(HttpServletRequest request) {
        request.setAttribute(REPLAY_ATTRIBUTE, Boolean.TRUE);
    }

    /**
     * Агент клиента и путь запроса уходят без усечения: их маскирует и лишь затем усекает фабрика
     * события, а усечение здесь оставляло на границе обрывок секрета, который шаблоны уже не узнают.
     */
    public ActivityRequestContext of(jakarta.servlet.http.HttpServletRequest request, Integer statusCode) {
        return new ActivityRequestContext(
                clientAddressResolver.resolve(request),
                text(request.getHeader("User-Agent")),
                cut(request.getMethod(), 8),
                text(request.getRequestURI()),
                requestId(request),
                statusCode,
                AuthenticationTrace.sessionId(request),
                AuthenticationTrace.method(request));
    }

    /** Идентификатор запроса: берётся из атрибута, иначе создаётся и запоминается в запросе. */
    public static String requestId(jakarta.servlet.http.HttpServletRequest request) {
        if (request.getAttribute(REQUEST_ID_ATTRIBUTE) instanceof String existing && !existing.isBlank()) {
            return existing;
        }
        String id = UUID.randomUUID().toString();
        request.setAttribute(REQUEST_ID_ATTRIBUTE, id);
        return id;
    }

    public record NoEffect(String errorCode, String errorMessage) {
    }

    private static String cut(String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.strip();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
