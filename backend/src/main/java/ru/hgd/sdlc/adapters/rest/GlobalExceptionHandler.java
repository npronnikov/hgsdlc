package ru.hgd.sdlc.adapters.rest;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.util.DisconnectedClientHelper;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.assistant.service.AssistantStreamHandler;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.shared.validation.StorageConstraints;
import ru.hgd.sdlc.application.shared.validation.ViolationWire;
import ru.hgd.sdlc.domain.shared.*;

import java.util.HashMap;
import java.util.List;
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

    @ExceptionHandler(ValidationException.class)
    public ResponseEntity<ApiError> handleValidation(ValidationException ex) {
        // Multi-error sources (e.g. FlowValidator) keep message = first error for existing
        // consumers and mirror the full list into details.errors for clients that show all.
        // Structured violations are additive: details.violations carries code/location/path/
        // message/params, while details.errors stays a string list for legacy consumers.
        Map<String, Object> details = null;
        java.util.List<ValidationViolation> violations = ex.getViolations();
        if (ex.getErrors() != null || violations != null) {
            Map<String, Object> body = new java.util.LinkedHashMap<>();
            if (ex.getErrors() != null) {
                body.put("errors", ex.getErrors());
            } else {
                body.put("errors", violations.stream().map(ValidationViolation::message).toList());
            }
            // Legacy-списки (graph/reference/publication rules) проецируются в
            // violations аддитивно: validation_failed + безопасный message без path.
            java.util.List<ValidationViolation> projected = violations != null
                    ? violations
                    : ViolationWire.projectLegacy(ex.getErrors());
            body.put("violations", projected.stream().map(GlobalExceptionHandler::violationWire).toList());
            if (ex.isViolationsTruncated()) {
                body.put("violations_truncated", true);
            }
            details = body;
        }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiError.of("validation_error", ex.getMessage(), details));
    }

    /** Wire-представление нарушения (адаптерный слой: domain не знает про JSON). */
    static Map<String, Object> violationWire(ValidationViolation violation) {
        return ViolationWire.wire(violation);
    }

    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<ApiError> handleNotFound(NotFoundException ex) {
        return error(HttpStatus.NOT_FOUND, "not_found", ex.getMessage());
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ApiError> handleConflict(ConflictException ex) {
        return error(HttpStatus.CONFLICT, "conflict", ex.getMessage());
    }

    /**
     * P01: проигравшая гонка optimistic-lock (@Version) — известный конфликт 409
     * со structured violation, а не 500. Сообщение не содержит SQL и внутренностей
     * сущности; полная причина остаётся в логе.
     */
    @ExceptionHandler({org.springframework.dao.OptimisticLockingFailureException.class,
            jakarta.persistence.OptimisticLockException.class})
    public ResponseEntity<ApiError> handleOptimisticLock(Throwable ex) {
        log.warn("optimistic_lock_conflict handler=global_exception type={}", ex.getClass().getSimpleName());
        String message = "Resource was modified concurrently; reload and retry";
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("errors", List.of(message));
        details.put("violations", List.of(violationWire(new ValidationViolation(
                ViolationCodes.VERSION_CONFLICT, ValidationViolation.Location.BODY, "", message, Map.of()))));
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ApiError.of("conflict", message, details));
    }

    @ExceptionHandler(AcpProcessLimitReachedException.class)
    public ResponseEntity<ApiError> handleAcpProcessLimitReached(AcpProcessLimitReachedException ex) {
        // Message routed through the ERROR_MESSAGES whitelist (never ex.getMessage(), which may be built
        // from the cause and carry launch command / workspace / OS text) — same #5 sanitization as handleAcpRuntime.
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiError.of(ex.getErrorCode(), AssistantStreamHandler.safeErrorMessage(ex), ex.getDetails()));
    }

    @ExceptionHandler(CapacityUnavailableException.class)
    public ResponseEntity<ApiError> handleCapacityUnavailable(CapacityUnavailableException ex) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiError.of(ex.getErrorCode(), AssistantStreamHandler.safeErrorMessage(ex), ex.getDetails()));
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
        return bodyBuilder.body(ApiError.of(code, AssistantStreamHandler.safeErrorMessage(ex), clientSafeDetails(details)));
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
        java.util.List<String> errors = new java.util.ArrayList<>();
        java.util.List<Map<String, Object>> violations = new java.util.ArrayList<>();
        for (FieldError fieldError : ex.getBindingResult().getFieldErrors()) {
            // Legacy field map keeps its shape (field -> message); multiple errors of one
            // field no longer overwrite each other in the additive errors/violations lists.
            details.put(fieldError.getField(), fieldError.getDefaultMessage());
            String message = fieldError.getDefaultMessage() == null
                    ? "Validation failed for field " + fieldError.getField()
                    : fieldError.getDefaultMessage();
            errors.add(message);
            violations.add(violationWire(ValidationViolation.body(ViolationCodes.VALIDATION_FAILED,
                    "/" + StorageConstraints.escapeSegment(fieldError.getField()), message)));
        }
        for (org.springframework.validation.ObjectError globalError : ex.getBindingResult().getGlobalErrors()) {
            String message = globalError.getDefaultMessage() == null
                    ? "Validation failed"
                    : globalError.getDefaultMessage();
            errors.add(message);
            violations.add(violationWire(ValidationViolation.body(ViolationCodes.VALIDATION_FAILED, "", message)));
        }
        if (!errors.isEmpty()) {
            details.put("errors", errors);
            details.put("violations", violations);
        }
        ApiError body = ApiError.of("validation_error", "Validation failed", details.isEmpty() ? null : details);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiError> handleMissingHeader(MissingRequestHeaderException ex) {
        ValidationViolation violation = ValidationViolation.header(ViolationCodes.REQUIRED,
                "/" + StorageConstraints.escapeSegment(ex.getHeaderName()),
                "Missing required header: " + ex.getHeaderName());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiError.of("validation_error", violation.message(), violationDetails(List.of(violation))));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiError> handleMissingParameter(MissingServletRequestParameterException ex) {
        // Обязательный query-параметр — штатная 400 с указанием поля, а не internal_error.
        ValidationViolation violation = ValidationViolation.query(ViolationCodes.REQUIRED,
                "/" + StorageConstraints.escapeSegment(ex.getParameterName()),
                ex.getParameterName() + " is required");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiError.of("validation_error", violation.message(), violationDetails(List.of(violation))));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiError> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED);
        java.util.Set<org.springframework.http.HttpMethod> supported = ex.getSupportedHttpMethods();
        if (supported != null && !supported.isEmpty()) {
            builder.header("Allow", supported.stream().map(org.springframework.http.HttpMethod::name)
                    .sorted().collect(java.util.stream.Collectors.joining(", ")));
        }
        return builder.body(ApiError.of("method_not_allowed",
                "HTTP method '" + ex.getMethod() + "' is not supported for this resource"));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiError> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex) {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(ApiError.of("unsupported_media_type", "Unsupported content type for this resource"));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiError> handlePayloadTooLarge(MaxUploadSizeExceededException ex) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(ApiError.of("payload_too_large", "Request body exceeds the allowed size limit"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleIllegalArgument(IllegalArgumentException ex) {
        return error(HttpStatus.BAD_REQUEST, "validation_error", ex.getMessage());
    }

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleUnreadableBody(org.springframework.http.converter.HttpMessageNotReadableException ex) {
        // Path-aware проекция без raw parser source/rejectedValue: берём тип-мишень и
        // путь из Jackson-контекста, координаты парсера — только номера строки/колонки.
        Throwable cause = ex.getCause();
        if (cause instanceof com.fasterxml.jackson.databind.exc.MismatchedInputException mismatched) {
            String pointer = jacksonPathToJsonPointer(mismatched);
            String label = pointer.isEmpty() ? "request body" : label(pointer);
            ValidationViolation violation;
            if (cause instanceof com.fasterxml.jackson.databind.exc.InvalidFormatException) {
                violation = ValidationViolation.body(ViolationCodes.INVALID_FORMAT, pointer,
                        label + " has invalid format");
            } else {
                String expected = mismatched.getTargetType() != null
                        ? mismatched.getTargetType().getSimpleName().toLowerCase(java.util.Locale.ROOT)
                        : "the expected type";
                violation = ValidationViolation.body(ViolationCodes.INVALID_TYPE, pointer,
                        label + " must be a valid " + expected,
                        Map.of("expected_type", expected));
            }
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(ApiError.of("validation_error", violation.message(), violationDetails(List.of(violation))));
        }
        if (cause instanceof com.fasterxml.jackson.core.JsonParseException parse) {
            String location = parse.getLocation() != null && parse.getLocation().getLineNr() > 0
                    ? " at line " + parse.getLocation().getLineNr() + ", column " + parse.getLocation().getColumnNr()
                    : "";
            ValidationViolation violation = ValidationViolation.body(ViolationCodes.INVALID_FORMAT, "",
                    "Request body is not valid JSON" + location);
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(ApiError.of("validation_error", violation.message(), violationDetails(List.of(violation))));
        }
        ValidationViolation violation = ValidationViolation.body(ViolationCodes.VALIDATION_FAILED, "",
                "Request body could not be parsed");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiError.of("validation_error", violation.message(), violationDetails(List.of(violation))));
    }

    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiError> handleArgumentTypeMismatch(
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException ex) {
        // Значение параметра не отражается (может быть секретом/курсором): только имя и ожидаемый тип.
        String name = ex.getName();
        String label = "/" + StorageConstraints.escapeSegment(name);
        Class<?> requiredType = ex.getRequiredType();
        boolean formatFailure = requiredType != null
                && (java.util.UUID.class.equals(requiredType)
                    || java.time.temporal.Temporal.class.isAssignableFrom(requiredType)
                    || requiredType.isEnum());
        ValidationViolation violation = formatFailure
                ? ValidationViolation.query(ViolationCodes.INVALID_FORMAT, label,
                        name + " has invalid format")
                : StorageConstraints.invalidTypeQuery(name, requiredType == null
                        ? null
                        : requiredType.getSimpleName().toLowerCase(java.util.Locale.ROOT));
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiError.of("validation_error", violation.message(), violationDetails(List.of(violation))));
    }

    private static Map<String, Object> violationDetails(java.util.List<ValidationViolation> violations) {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("errors", violations.stream().map(ValidationViolation::message).toList());
        details.put("violations", violations.stream().map(GlobalExceptionHandler::violationWire).toList());
        return details;
    }

    /**
     * Конвертирует структурированный Jackson-путь в RFC 6901 JSON Pointer.
     * Первый reference (корневой объект) не имеет имени поля и не добавляется.
     */
    static String jacksonPathToJsonPointer(com.fasterxml.jackson.databind.JsonMappingException mapping) {
        StringBuilder out = new StringBuilder();
        for (com.fasterxml.jackson.databind.JsonMappingException.Reference reference : mapping.getPath()) {
            if (reference.getFieldName() != null) {
                out.append('/').append(StorageConstraints.escapeSegment(reference.getFieldName()));
            } else if (reference.getIndex() >= 0) {
                out.append('/').append(reference.getIndex());
            }
        }
        return out.toString();
    }

    private static String label(String jsonPointer) {
        int idx = jsonPointer.lastIndexOf('/');
        String leaf = idx < 0 ? jsonPointer : jsonPointer.substring(idx + 1);
        return leaf.isEmpty() ? "document" : leaf;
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
