package ru.hgd.sdlc.adapters.http;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.util.DisconnectedClientHelper;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.execution.exception.AcpClientErrors;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.execution.exception.GateWorkerCallException;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.settings.CatalogOwnerUnavailableException;
import ru.hgd.sdlc.application.settings.CatalogPrPendingException;
import ru.hgd.sdlc.domain.shared.*;
import ru.hgd.sdlc.domain.useractivity.JournalUnavailableException;

import java.util.HashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(RunModelException.class)
    public ResponseEntity<ApiError> handleRunModel(RunModelException ex) {
        HttpStatus status = switch (ex.getErrorCode()) {
            case "CODING_AGENT_MODEL_CATALOG_UNAVAILABLE" -> HttpStatus.SERVICE_UNAVAILABLE;
            case "RUN_MODEL_CONFIRMATION_STALE" -> HttpStatus.CONFLICT;
            default -> HttpStatus.BAD_REQUEST;
        };
        return ResponseEntity.status(status).body(ApiError.of(ex.getErrorCode(), ex.getMessage()));
    }

    @ExceptionHandler(RunWorkerUnavailableException.class)
    public ResponseEntity<ApiError> handleRunWorkerUnavailable(RunWorkerUnavailableException ex) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).contentType(MediaType.APPLICATION_JSON)
                .body(ApiError.of("run_worker_unavailable", ex.getMessage()));
    }

    @ExceptionHandler(CatalogOwnerUnavailableException.class)
    public ResponseEntity<ApiError> handleCatalogOwnerUnavailable(CatalogOwnerUnavailableException ex) {
        return error(HttpStatus.SERVICE_UNAVAILABLE, "catalog_owner_unavailable", ex.getMessage());
    }

    @ExceptionHandler(CatalogPrPendingException.class)
    public ResponseEntity<ApiError> handleCatalogPrPending(CatalogPrPendingException ex) {
        return error(HttpStatus.CONFLICT, "catalog_pr_pending", ex.getMessage());
    }

    @ExceptionHandler(GateWorkerCallException.class)
    public ResponseEntity<ApiError> handleGateWorkerCall(GateWorkerCallException ex) {
        var response = ResponseEntity.status(ex.status()).contentType(MediaType.APPLICATION_JSON);
        if (ex.retryAfter() != null) {
            response.header("Retry-After", ex.retryAfter());
        }
        return response.body(ApiError.of(ex.code(), ex.getMessage(), ex.details()));
    }

    @ExceptionHandler(ValidationException.class)
    public ResponseEntity<ApiError> handleValidation(ValidationException ex) {
        // Multi-error sources (e.g. FlowValidator) keep message = first error for existing
        // consumers and mirror the full list into details.errors for clients that show all.
        Map<String, Object> details = ex.getErrors() == null ? null : Map.of("errors", ex.getErrors());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiError.of("validation_error", ex.getMessage(), details));
    }

    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<ApiError> handleNotFound(NotFoundException ex) {
        return error(HttpStatus.NOT_FOUND, "not_found", ex.getMessage());
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ApiError> handleConflict(ConflictException ex) {
        // A streaming request can conflict before the first NDJSON event.
        return ResponseEntity.status(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
                .body(ApiError.of("conflict", ex.getMessage()));
    }

    @ExceptionHandler(AcpProcessLimitReachedException.class)
    public ResponseEntity<ApiError> handleAcpProcessLimitReached(AcpProcessLimitReachedException ex) {
        // Message routed through the ERROR_MESSAGES whitelist (never ex.getMessage(), which may be built
        // from the cause and carry launch command / workspace / OS text) — same #5 sanitization as handleAcpRuntime.
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiError.of(ex.getErrorCode(), AcpClientErrors.safeErrorMessage(ex), ex.getDetails()));
    }

    @ExceptionHandler(CapacityUnavailableException.class)
    public ResponseEntity<ApiError> handleCapacityUnavailable(CapacityUnavailableException ex) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiError.of(ex.getErrorCode(), AcpClientErrors.safeErrorMessage(ex), ex.getDetails()));
    }

    @ExceptionHandler(AcpRuntimeException.class)
    public ResponseEntity<ApiError> handleAcpRuntime(AcpRuntimeException ex) {
        // ACP_ASSISTANT_BUSY carries retry_after_seconds in its details (#2): surface
        // it as the standard HTTP Retry-After header so clients back off rather than
        // hammer a saturated assistant pool, and preserve the specific error code.
        String code = ex.getErrorCode() != null ? ex.getErrorCode() : "acp_error";
        Map<String, Object> details = ex.getDetails();
        long retryAfter = retryAfterSeconds(details);
        var bodyBuilder = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE);
        if (retryAfter > 0) {
            bodyBuilder.header("Retry-After", Long.toString(retryAfter));
        }
        // Only echo client-safe detail keys back; the store may populate capacity
        // internals (max_sessions / max_live_processes / live_processes) which are
        // a real-time load signal an attacker must not read. Message is routed through the
        // same ERROR_MESSAGES whitelist as the stream path — never the raw ex.getMessage(),
        // which is built from the cause and may carry the launch command / workspace / OS text.
        return bodyBuilder.body(ApiError.of(code, AcpClientErrors.safeErrorMessage(ex), clientSafeDetails(details)));
    }

    @ExceptionHandler(ForbiddenException.class)
    public ResponseEntity<ApiError> handleForbidden(ForbiddenException ex, HttpServletRequest request) {
        // Доменные проверки доступа (requireRunView и т.п.): 403 для легитимного пользователя —
        // почти всегда рассинхрон прав, поэтому фиксируем путь одной строкой, без стектрейса.
        log.warn("access_denied path={} detail={}", request.getRequestURI(), ex.getMessage());
        return error(HttpStatus.FORBIDDEN, "forbidden", ex.getMessage());
    }

    @ExceptionHandler({AuthorizationDeniedException.class, AccessDeniedException.class})
    public ResponseEntity<ApiError> handleAccessDenied(RuntimeException ex, HttpServletRequest request) {
        // @PreAuthorize-отказы: молчать нельзя (не видно ошибочных 403), полный стектрейс —
        // шум; одна строка с URI достаточно для диагностики.
        log.warn("access_denied path={} detail={}", request.getRequestURI(), ex.getMessage());
        return error(HttpStatus.FORBIDDEN, "forbidden", ex.getMessage());
    }

    @ExceptionHandler(UnprocessableEntityException.class)
    public ResponseEntity<ApiError> handleUnprocessable(UnprocessableEntityException ex) {
        return error(HttpStatus.UNPROCESSABLE_ENTITY, "unprocessable_entity", ex.getMessage());
    }

    @ExceptionHandler(AuthException.class)
    public ResponseEntity<ApiError> handleAuth(AuthException ex) {
        return error(HttpStatus.UNAUTHORIZED, "unauthorized", ex.getMessage());
    }

    @ExceptionHandler(JournalUnavailableException.class)
    public ResponseEntity<ApiError> handleJournalUnavailable(JournalUnavailableException ex) {
        // причина уже записана в журнале приложения тем, кто отклонил операцию
        return error(HttpStatus.SERVICE_UNAVAILABLE, JournalUnavailableException.ERROR_CODE, ex.getMessage());
    }

    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public ResponseEntity<ApiError> handleAsyncClientGone(Exception ex) {
        // Клиент ушёл посреди SSE/NDJSON-стрима (вкладка закрыта, разрыв сети, logout):
        // Spring помечает async-ответ непригодным и диспетчеризует завершение. Это штатное
        // окончание стрима, а не внутренняя ошибка — без ERROR-стектрейса, в DEBUG.
        // Ответ уже не дойдёт (сокет мёртв), 204 ничего не пишет в закоммиченный поток.
        log.debug("async_client_gone: {}", ex.getMessage());
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleInvalidArguments(MethodArgumentNotValidException ex) {
        Map<String, Object> details = new HashMap<>();
        for (FieldError fieldError : ex.getBindingResult().getFieldErrors()) {
            details.put(fieldError.getField(), fieldError.getDefaultMessage());
        }
        ApiError body = ApiError.of("validation_error", "Validation failed", details);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiError> handleMissingHeader(MissingRequestHeaderException ex) {
        String message = "Missing required header: " + ex.getHeaderName();
        return error(HttpStatus.BAD_REQUEST, "validation_error", message);
    }

    @ExceptionHandler({MissingServletRequestParameterException.class, MissingServletRequestPartException.class})
    public ResponseEntity<ApiError> handleMissingRequestValue(Exception ex) {
        String message = ex instanceof MissingServletRequestParameterException parameter
                ? "Missing required parameter: " + parameter.getParameterName()
                : "Missing required part: " + ((MissingServletRequestPartException) ex).getRequestPartName();
        return error(HttpStatus.BAD_REQUEST, "validation_error", message);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiError> handleUnsupportedMediaType(HttpMediaTypeNotSupportedException ex) {
        // Spring повторяет в тексте Content-Type запроса: клиенту и журналу достаточно факта отказа
        return clientError(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported_media_type", "Unsupported media type");
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<ApiError> handleNotAcceptable(HttpMediaTypeNotAcceptableException ex) {
        return clientError(HttpStatus.NOT_ACCEPTABLE, "not_acceptable", "Not acceptable");
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiError> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        ResponseEntity.BodyBuilder response =
                ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).contentType(MediaType.APPLICATION_JSON);
        if (ex.getSupportedMethods() != null) {
            response.header(HttpHeaders.ALLOW, String.join(", ", ex.getSupportedMethods()));
        }
        return response.body(ApiError.of("method_not_allowed", "Method not allowed"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleIllegalArgument(IllegalArgumentException ex) {
        return error(HttpStatus.BAD_REQUEST, "validation_error", ex.getMessage());
    }

    @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ApiError> handleMalformedRequest(Exception ex) {
        return error(HttpStatus.BAD_REQUEST, "validation_error", "Malformed request body or parameter");
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiError> handleNoResourceFound(NoResourceFoundException ex) {
        return error(HttpStatus.NOT_FOUND, "not_found", ex.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnhandled(Exception ex) {
        if (DisconnectedClientHelper.isClientDisconnectedException(ex)) {
            return handleAsyncClientGone(ex);
        }
        log.error("request_failed error_code=internal_error handler=global_exception", ex);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", "Internal server error");
    }

    private ResponseEntity<ApiError> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(ApiError.of(code, message));
    }

    /**
     * Запрос с несогласованным Accept или чужим Content-Type: тело ошибки согласуется с теми же
     * заголовками и может быть отвергнуто, поэтому пишется как JSON независимо от них.
     */
    private static ResponseEntity<ApiError> clientError(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .body(ApiError.of(code, message));
    }

    private static long retryAfterSeconds(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return 0;
        }
        Object value = details.get("retry_after_seconds");
        if (value instanceof Number number) {
            return Math.max(0, number.longValue());
        }
        if (value != null) {
            try {
                return Math.max(0, Long.parseLong(value.toString()));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    /**
     * Detail keys that are safe to echo to the client. Anything else (capacity
     * internals such as max_sessions / max_live_processes / live_processes) is
     * dropped from the response body and stays server-side.
     */
    private static final java.util.Set<String> CLIENT_SAFE_DETAIL_KEYS = java.util.Set.of("retry_after_seconds");

    private static Map<String, Object> clientSafeDetails(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return null;
        }
        Map<String, Object> safe = null;
        for (String key : CLIENT_SAFE_DETAIL_KEYS) {
            Object value = details.get(key);
            if (value != null) {
                if (safe == null) {
                    safe = new HashMap<>();
                }
                safe.put(key, value);
            }
        }
        return safe;
    }
}
