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

/**
 * Вход, отклонённый до службы: пустой логин или пароль, неразбираемое тело. Ответ строит общий
 * обработчик ошибок, до службы входа, которая пишет неудачные попытки, запрос не доходит —
 * попытка не оставляла следа, поэтому совет передаёт её журналу действий ({@link LoginFailureJournal}):
 * поля отклонённого тела, какие связывание успело собрать. Событие и все его факты строит журнал.
 * Запись идёт после того, как ответ собран, и до того, как он уходит клиенту.
 */
@RestControllerAdvice(assignableTypes = AuthController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LoginFailureAdvice {

    private final GlobalExceptionHandler errors;
    // Журнал — необязательная зависимость: в урезанных контекстах тестов его бинов нет
    private final LoginFailureJournal journal;

    public LoginFailureAdvice(GlobalExceptionHandler errors, ObjectProvider<LoginFailureJournal> journal) {
        this.errors = errors;
        this.journal = journal.getIfAvailable();
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> invalidLogin(MethodArgumentNotValidException ex, HttpServletRequest request) {
        ResponseEntity<ApiError> response = errors.handleInvalidArguments(ex);
        // тело объектом другого строения — логина и пароля нет
        LoginRequest login = ex.getBindingResult().getTarget() instanceof LoginRequest bound ? bound : null;
        record(request, response.getStatusCode().value(),
                login == null ? null : login.getUsername(), login == null ? null : login.getPassword());
        return response;
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> unreadableLogin(HttpMessageNotReadableException ex, HttpServletRequest request) {
        ResponseEntity<ApiError> response = errors.handleMalformedRequest(ex);
        record(request, response.getStatusCode().value(), null, null);
        return response;
    }

    private void record(HttpServletRequest request, int status, String rawLogin, String rawPassword) {
        if (journal != null && journal.isEnabled()) {
            journal.loginRejected(request, status, rawLogin, rawPassword);
        }
    }
}
