package ru.hgd.sdlc.adapters.http;

import jakarta.servlet.http.HttpServletRequest;

import java.util.UUID;

/**
 * Идентификатор HTTP-запроса: один на запрос, им ответ и события журнала действий узнают общий след.
 * Слою безопасности он нужен без журнала — идентификатор возвращается клиенту и в ролях, где журнал
 * не ведётся.
 */
public final class RequestId {
    /** Заголовок ответа с идентификатором запроса — тот же идентификатор стоит в событиях журнала. */
    public static final String HEADER = "X-Request-Id";
    private static final String ATTRIBUTE = RequestId.class.getName() + ".requestId";

    private RequestId() {
    }

    /** Идентификатор запроса: берётся из атрибута, иначе создаётся и запоминается в запросе. */
    public static String of(HttpServletRequest request) {
        if (request.getAttribute(ATTRIBUTE) instanceof String existing && !existing.isBlank()) {
            return existing;
        }
        String id = UUID.randomUUID().toString();
        request.setAttribute(ATTRIBUTE, id);
        return id;
    }
}
