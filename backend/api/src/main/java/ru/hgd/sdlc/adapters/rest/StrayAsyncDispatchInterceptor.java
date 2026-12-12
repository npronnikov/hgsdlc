package ru.hgd.sdlc.adapters.rest;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.async.WebAsyncUtils;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Гасит «осиротевшие» ASYNC-диспетчеризации: Tomcat завершает async-запрос, но concurrent
 * result ещё не установлен (гонка при обрыве SSE-клиента — StandardServletAsyncWebRequest
 * диспетчеризует самостоятельно, параллельно инициатору emitter.complete*). Spring MVC в
 * таком случае ПОВТОРНО вызывает контроллер:
 * - при мёртвой к этому моменту сессии (logout/TTL) аргумент Authentication == null →
 *   NPE в {@code events()}, а затем совет не может записать ApiError в ответ с
 *   выставленным Content-Type text/event-stream → WARN «Failure in @ExceptionHandler»;
 * - при живой — молчаливый дубль SSE-подписки на event bus и второго heartbeat.
 * Повторный вызов здесь смысла не имеет никогда: результат async-запроса уже отработан
 * (или сокет мёртв), ответ обычно закоммичен. Легитимные ASYNC-диспетчеризации несут
 * результат и проходят насквозь.
 */
@Component
public class StrayAsyncDispatchInterceptor implements HandlerInterceptor {
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (DispatcherType.ASYNC.equals(request.getDispatcherType())
                && !WebAsyncUtils.getAsyncManager(request).hasConcurrentResult()) {
            return false;
        }
        return true;
    }
}
