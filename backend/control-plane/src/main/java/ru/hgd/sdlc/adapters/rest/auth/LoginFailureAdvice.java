package ru.hgd.sdlc.adapters.rest.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import ru.hgd.sdlc.adapters.http.ApiError;
import ru.hgd.sdlc.adapters.http.GlobalExceptionHandler;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.AttemptedLogin;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * Вход, отклонённый до службы: пустой логин или пароль, неразбираемое тело. Ответ строит общий
 * обработчик ошибок, до службы входа, которая пишет неудачные попытки, запрос не доходит —
 * попытка не оставляла следа. Журнал тело не читает: годится только логин, который связывание
 * успело собрать; пароль не читается никогда. Введённый логин журнал хранит в том же виде,
 * что и служба входа: целиком, только если он называет учётную запись.
 */
@RestControllerAdvice(assignableTypes = AuthController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LoginFailureAdvice {

    private static final String VALIDATION_FAILED_MESSAGE = "Validation failed";
    private static final String MALFORMED_REQUEST_MESSAGE = "Malformed request body or parameter";

    private final GlobalExceptionHandler errors;
    // Журнал — необязательная зависимость: в урезанных контекстах тестов его бинов нет
    private final UserActivityRecorder recorder;
    private final ServletRequestContextAdapter contextAdapter;
    private final UserRepository users;

    public LoginFailureAdvice(GlobalExceptionHandler errors,
                              ObjectProvider<UserActivityRecorder> recorder,
                              ObjectProvider<ServletRequestContextAdapter> contextAdapter,
                              ObjectProvider<UserRepository> users) {
        this.errors = errors;
        this.recorder = recorder.getIfAvailable();
        this.contextAdapter = contextAdapter.getIfAvailable();
        this.users = users.getIfAvailable();
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> invalidLogin(MethodArgumentNotValidException ex, HttpServletRequest request) {
        ResponseEntity<ApiError> response = errors.handleInvalidArguments(ex);
        record(request, response.getStatusCode().value(), attemptedUsername(ex), fields(ex));
        return response;
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> unreadableLogin(HttpMessageNotReadableException ex, HttpServletRequest request) {
        ResponseEntity<ApiError> response = errors.handleMalformedRequest(ex);
        record(request, response.getStatusCode().value(), null, MALFORMED_REQUEST_MESSAGE);
        return response;
    }

    private void record(HttpServletRequest request, int status, String username, String message) {
        if (recorder == null) {
            return;
        }
        // как у всякого неудачного входа: логин, который пытались предъявить, и ничего из пароля;
        // в поле логина по ошибке вводят пароль — текст без учётной записи хранится сокращённо
        String attempted = AttemptedLogin.journalForm(username, null, accountExists(username));
        recorder.recordIndependent(UserActivityRecord.builder()
                .type(UserActivityType.LOGIN_FAILED)
                .action("auth.login")
                .userId(attempted)
                .result(ActivityResult.DENIED)
                .errorCode("validation_error")
                .errorMessage(message)
                .details(Map.of("attempted_username", attempted))
                .context(contextAdapter == null ? null : contextAdapter.of(request, status))
                .build());
    }

    /**
     * Есть ли учётная запись с таким логином. Если проверить нельзя, считается, что её нет:
     * сокращённый логин в журнале лучше возможного пароля в нём.
     */
    private boolean accountExists(String username) {
        if (users == null || username == null || username.isBlank()) {
            return false;
        }
        try {
            return users.findByUsername(username).isPresent();
        } catch (RuntimeException lookupFailure) {
            return false;
        }
    }

    /** Логин из тела, если связывание его собрало; тело объектом другого строения — логина нет. */
    private static String attemptedUsername(MethodArgumentNotValidException ex) {
        return ex.getBindingResult().getTarget() instanceof LoginRequest login ? login.getUsername() : null;
    }

    /** Имена отклонённых полей — без введённых значений. */
    private static String fields(MethodArgumentNotValidException ex) {
        String fields = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField()).distinct().collect(Collectors.joining(", "));
        return fields.isEmpty() ? VALIDATION_FAILED_MESSAGE : VALIDATION_FAILED_MESSAGE + ": " + fields;
    }
}
