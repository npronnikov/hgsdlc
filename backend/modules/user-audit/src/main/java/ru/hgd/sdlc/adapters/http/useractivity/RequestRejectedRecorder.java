package ru.hgd.sdlc.adapters.http.useractivity;

import lombok.RequiredArgsConstructor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.security.web.firewall.RequestRejectedHandler;

/**
 * Запрос, отклонённый межсетевым экраном security-цепочки, — событие журнала. Экран срабатывает
 * до аутентификации и подбора обработчика, поэтому о запросе известно только то, что видит клиент:
 * метод и путь; текст причины экрана журнал не хранит. Действующий вход в заголовке журнал опознаёт
 * сам (см. {@link AccessDeniedRecorder}). Ответ клиенту отправляет следующий обработчик составного —
 * этот только записывает.
 */
@RequiredArgsConstructor
public final class RequestRejectedRecorder implements RequestRejectedHandler {

    private final AccessDeniedRecorder accessDeniedRecorder;

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, RequestRejectedException rejection) {
        // запрос не доходит до перехватчика MVC: идентификатор запроса события возвращается здесь
        response.setHeader(ServletRequestContextAdapter.REQUEST_ID_HEADER,
                ServletRequestContextAdapter.requestId(request));
        if (accessDeniedRecorder != null) {
            accessDeniedRecorder.recordRejected(request, HttpServletResponse.SC_BAD_REQUEST);
        }
    }
}
