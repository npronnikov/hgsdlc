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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;

@RestControllerAdvice
public class ApiResponseBodyAdvice implements ResponseBodyAdvice<Object> {
    /** Факты ответа для журнала действий; null — журнал в этой роли не ведётся. */
    private final ResponseFacts responseFacts;

    /** Без журнала: ответ только оборачивается. */
    public ApiResponseBodyAdvice() {
        this.responseFacts = null;
    }

    @Autowired
    public ApiResponseBodyAdvice(ObjectProvider<ResponseFacts> responseFacts) {
        this.responseFacts = responseFacts.getIfAvailable();
    }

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
            // отказ и «нет содержимого» остаются как есть — с конвертом успеха их не читают ни клиент, ни журнал
            if (status >= 400 || status == 204) {
                return body;
            }
            if (responseFacts == null) {
                return ApiResponse.ok(body);
            }
            if (request instanceof ServletServerHttpRequest servletRequest) {
                responseFacts.capture(servletRequest.getServletRequest(), body);
            }
        }

        return ApiResponse.ok(body);
    }
}
