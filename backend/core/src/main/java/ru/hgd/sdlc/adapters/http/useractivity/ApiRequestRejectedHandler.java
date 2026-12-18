package ru.hgd.sdlc.adapters.http.useractivity;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.security.web.firewall.RequestRejectedHandler;
import ru.hgd.sdlc.adapters.http.ApiError;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Ответ на запрос, отклонённый межсетевым экраном security-цепочки, — в общем конверте API ошибок
 * ({@code {"status":"error","error":{"code":…,"message":…}}}), как всякий другой отказ, а не
 * стандартной страницей ошибки. Записывается прямо в ответ: {@code sendError} уходит в ERROR-диспетчеризацию,
 * где цепочка применяется к странице ошибки повторно. Причина отказа, которую называет экран, клиенту
 * не передаётся — она о правилах экрана.
 */
public final class ApiRequestRejectedHandler implements RequestRejectedHandler {

    public static final String CODE = "request_rejected";
    public static final String MESSAGE = "The request was rejected";

    private final ObjectMapper objectMapper;

    public ApiRequestRejectedHandler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public void handle(jakarta.servlet.http.HttpServletRequest request, HttpServletResponse response,
                       RequestRejectedException rejection) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), ApiError.of(CODE, MESSAGE));
    }
}
