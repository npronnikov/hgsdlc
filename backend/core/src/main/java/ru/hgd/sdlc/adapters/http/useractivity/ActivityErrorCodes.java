package ru.hgd.sdlc.adapters.http.useractivity;

import org.springframework.beans.TypeMismatchException;
import org.springframework.validation.BindException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingRequestValueException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.GateWorkerCallException;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.settings.CatalogOwnerUnavailableException;
import ru.hgd.sdlc.application.settings.CatalogPrPendingException;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.UnprocessableEntityException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.useractivity.JournalUnavailableException;

/**
 * Код ошибки события журнала — тот же машинный код, что общий обработчик исключений возвращает
 * клиенту: у доменных исключений он собственный, у прочих — стабильное имя ({@code validation_error},
 * {@code conflict}, {@code not_found}, {@code internal_error}). Имя класса исключением не является:
 * это деталь реализации, которая меняется от рефакторинга к рефакторингу.
 */
public final class ActivityErrorCodes {

    private ActivityErrorCodes() {
    }

    /** {@code status} — код состояния ответа: им код заменяется там, где исключения не было. */
    public static String of(Throwable failure, int status) {
        if (failure == null) {
            return status >= 400 ? "http_" + status : null;
        }
        if (failure instanceof ValidationException || failure instanceof IllegalArgumentException
                || failure instanceof BindException
                || failure instanceof HttpMessageNotReadableException
                || failure instanceof ServletRequestBindingException || failure instanceof MissingRequestValueException
                || failure instanceof TypeMismatchException) {
            return "validation_error";
        }
        if (failure instanceof NotFoundException || failure instanceof NoResourceFoundException) {
            return "not_found";
        }
        if (failure instanceof ConflictException) {
            return "conflict";
        }
        if (failure instanceof UnprocessableEntityException) {
            return "unprocessable_entity";
        }
        if (failure instanceof ForbiddenException) {
            return "forbidden";
        }
        if (failure instanceof AuthException) {
            return "unauthorized";
        }
        if (failure instanceof RunModelException runModel && runModel.getErrorCode() != null) {
            return runModel.getErrorCode();
        }
        if (failure instanceof AcpRuntimeException acp) {
            return acp.getErrorCode() != null ? acp.getErrorCode() : "acp_error";
        }
        if (failure instanceof GateWorkerCallException gateWorker) {
            return gateWorker.code();
        }
        if (failure instanceof RunWorkerUnavailableException) {
            return "run_worker_unavailable";
        }
        if (failure instanceof CatalogOwnerUnavailableException) {
            return "catalog_owner_unavailable";
        }
        if (failure instanceof CatalogPrPendingException) {
            return "catalog_pr_pending";
        }
        if (failure instanceof JournalUnavailableException) {
            return JournalUnavailableException.ERROR_CODE;
        }
        if (failure instanceof HttpMediaTypeNotSupportedException) {
            return "unsupported_media_type";
        }
        if (failure instanceof HttpMediaTypeNotAcceptableException) {
            return "not_acceptable";
        }
        if (failure instanceof HttpRequestMethodNotSupportedException) {
            return "method_not_allowed";
        }
        return status >= 500 ? "internal_error" : failure.getClass().getSimpleName();
    }
}
