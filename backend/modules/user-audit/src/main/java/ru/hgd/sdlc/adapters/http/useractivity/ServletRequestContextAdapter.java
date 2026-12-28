package ru.hgd.sdlc.adapters.http.useractivity;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.adapters.http.RequestId;
import ru.hgd.sdlc.application.useractivity.model.ActivityActor;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.adapters.http.auth.AuthenticationTrace;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.domain.auth.User;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Контекст текущего HTTP-запроса для журнала действий. Идентификатор запроса
 * генерируется один раз и переиспользуется всеми событиями этого запроса.
 * <p>
 * IP берётся из соединения с бэкендом; для доверенных обратных прокси
 * ({@code user-audit.trusted-proxies}) — из X-Forwarded-For, см.
 * {@link ClientAddressResolver}. Заголовок от всех остальных адресов игнорируется:
 * его может подделать сам клиент.
 */
@Component
public class ServletRequestContextAdapter
        implements ActivityRequestContextPort {

    /** Заголовок ответа с идентификатором запроса — тот же идентификатор стоит в событиях журнала. */
    public static final String REQUEST_ID_HEADER = RequestId.HEADER;
    /**
     * Подробности действия, которые запросу оставили служба (через порт) или контроллер: перехватчик
     * соединяет их с деталями события. Атрибут один — пишут в него с обеих сторон слоёв.
     */
    public static final String REQUEST_DETAILS_ATTRIBUTE = ServletRequestContextAdapter.class.getName() + ".requestDetails";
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
    public void addDetails(Map<String, Object> details) {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes servlet) {
            addRequestDetails(servlet.getRequest(), details);
        }
    }

    /** Подробности действия в запрос: пустые не добавляются, позднейшие заменяют одноимённые. */
    public static void addRequestDetails(HttpServletRequest request, Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return;
        }
        Map<String, Object> collected = requestDetails(request);
        // пустое значение не добавляется: код запроса оставляет ключ и тогда, когда нечего назвать
        // (создание записи не знает версии, от которой сохраняют)
        details.forEach((key, value) -> {
            if (value != null) {
                collected.put(key, value);
            }
        });
        request.setAttribute(REQUEST_DETAILS_ATTRIBUTE, collected);
    }

    /** Копия подробностей действия запроса; пустая, если их никто не оставлял. */
    public static Map<String, Object> requestDetails(HttpServletRequest request) {
        return copyOf(request.getAttribute(REQUEST_DETAILS_ATTRIBUTE));
    }

    /** Копия подробностей без пустых имён и значений: журнал не получит ключа «null». */
    private static Map<String, Object> copyOf(Object stored) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (stored instanceof Map<?, ?> details) {
            for (Map.Entry<?, ?> entry : details.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    copy.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
        }
        return copy;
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
                AuthenticationTrace.method(request),
                // только от доверенного прокси: идентификатор запроса на нём, идентификатор события — свой
                clientAddressResolver.upstreamRequestId(request));
    }

    /** Идентификатор запроса: берётся из атрибута, иначе создаётся и запоминается в запросе. */
    public static String requestId(jakarta.servlet.http.HttpServletRequest request) {
        // идентификатор один на запрос: security-цепочка возвращает его клиенту и без журнала
        return RequestId.of(request);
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
