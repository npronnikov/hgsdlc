package ru.hgd.sdlc.adapters.http.useractivity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.security.web.firewall.RequestRejectedHandler;

/**
 * Запрос, отклонённый межсетевым экраном security-цепочки, — событие журнала. Экран срабатывает
 * до аутентификации и подбора обработчика, поэтому запись анонимна и знает о запросе только
 * то, что видит клиент: путь и причину отказа. Ответ клиенту отправляет следующий обработчик
 * составного — этот только записывает.
 */
public final class RequestRejectedRecorder implements RequestRejectedHandler {

    private final AccessDeniedRecorder accessDeniedRecorder;

    public RequestRejectedRecorder(AccessDeniedRecorder accessDeniedRecorder) {
        this.accessDeniedRecorder = accessDeniedRecorder;
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, RequestRejectedException rejection) {
        // запрос не доходит до перехватчика MVC: идентификатор запроса события возвращается здесь
        response.setHeader(ServletRequestContextAdapter.REQUEST_ID_HEADER,
                ServletRequestContextAdapter.requestId(request));
        if (accessDeniedRecorder != null) {
            accessDeniedRecorder.recordRejected(request, HttpServletResponse.SC_BAD_REQUEST, rejection.getMessage());
        }
    }
}
