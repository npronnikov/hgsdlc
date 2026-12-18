package ru.hgd.sdlc.adapters.http;

import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.util.Map;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityResponseFacts;

@RestControllerAdvice
public class ApiResponseBodyAdvice implements ResponseBodyAdvice<Object> {
    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(
            Object body,
            MethodParameter returnType,
            MediaType selectedContentType,
            Class<? extends HttpMessageConverter<?>> selectedConverterType,
            ServerHttpRequest request,
            ServerHttpResponse response
    ) {
        String path = request.getURI().getPath();
        if (!path.startsWith("/api")) {
            return body;
        }
        if (body instanceof ApiResponse<?> || body instanceof ApiError || body instanceof PlainApiResponse
                || body instanceof byte[]) {
            return body;
        }

        if (response instanceof ServletServerHttpResponse servletResponse) {
            int status = servletResponse.getServletResponse().getStatus();
            if (status >= 400 || status == 204) {
                // текст отказа маршрута, который отвечает им при ошибке: журналу он нужен для причины
                if (status >= 400 && request instanceof ServletServerHttpRequest servletRequest && body instanceof Map<?, ?>) {
                    ActivityResponseFacts.captureError(servletRequest.getServletRequest(), body);
                }
                return body;
            }
            if (request instanceof ServletServerHttpRequest servletRequest) {
                ActivityResponseFacts.capture(servletRequest.getServletRequest(), body);
            }
        }

        return ApiResponse.ok(body);
    }
}
