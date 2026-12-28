package ru.hgd.sdlc.adapters.rest.useractivity;

import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import ru.hgd.sdlc.adapters.http.ApiError;
import ru.hgd.sdlc.domain.useractivity.JournalUnavailableException;

/**
 * Журнал не отвечает на чтение: клиент получает 503 в общем конверте ошибок. Обработчик живёт
 * вместе с журналом — тип исключения относится к его контрактам, и роли без журнала он не нужен.
 * Приоритет выше общего обработчика: тот тоже не заказан, и без него выбор между ними не определён.
 */
@Order(0)
@RestControllerAdvice
public class JournalUnavailableAdvice {

    @ExceptionHandler(JournalUnavailableException.class)
    public ResponseEntity<ApiError> handleJournalUnavailable(JournalUnavailableException ex) {
        // причина уже записана в журнале приложения службой чтения
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiError.of(JournalUnavailableException.ERROR_CODE, ex.getMessage()));
    }
}
