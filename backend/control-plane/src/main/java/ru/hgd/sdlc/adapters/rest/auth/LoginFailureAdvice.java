package ru.hgd.sdlc.adapters.rest.auth;

import ru.hgd.sdlc.adapters.http.ApiError;
import ru.hgd.sdlc.adapters.http.GlobalExceptionHandler;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;

import java.util.stream.Collectors;

/**
 * Вход, отклонённый до службы: пустой логин или пароль, неразбираемое тело. Ответ строит общий
 * обработчик ошибок, до службы входа, которая пишет неудачные попытки, запрос не доходит —
 * попытка не оставляла следа, поэтому совет пишет её в журнал действий сам. Событие строит журнал
 * ({@link LoginFailureJournal}); совет передаёт ему логин, который связывание успело собрать, и то,
 * называет ли этот логин учётную запись. Пароль не читается никогда. Запись идёт после того, как
 * ответ собран, и до того, как он уходит клиенту.
 */
@RestControllerAdvice(assignableTypes = AuthController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LoginFailureAdvice {

    private static final String VALIDATION_FAILED_MESSAGE = "Validation failed";
    private static final String MALFORMED_REQUEST_MESSAGE = "Malformed request body or parameter";

    private final GlobalExceptionHandler errors;
    // Журнал — необязательная зависимость: в урезанных контекстах тестов его бинов нет
    private final LoginFailureJournal journal;
    private final UserRepository users;

    public LoginFailureAdvice(GlobalExceptionHandler errors,
                              ObjectProvider<LoginFailureJournal> journal,
                              ObjectProvider<UserRepository> users) {
        this.errors = errors;
        this.journal = journal.getIfAvailable();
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
        // журнала в контексте нет — учётную запись введённого логина искать не нужно
        if (journal == null || !journal.isEnabled()) {
            return;
        }
        boolean known = accountExists(username);
        journal.loginRejected(request, status, username, known, message);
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
