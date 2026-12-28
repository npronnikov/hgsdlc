package ru.hgd.sdlc.adapters.http;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Факты ответа, которые совет ответа оставляет в запросе для журнала действий: числа, идентификаторы
 * показанных записей, текст отказа маршрута. Тело ответа наружу не передаётся. Реализует его только
 * журнал действий; без журнала совет просто оборачивает ответ.
 */
public interface ResponseFacts {

    /** Успешный ответ или ответ без ошибки. */
    void capture(HttpServletRequest request, Object body);

    /** Ответ с ошибкой: из словаря вида {@code {accepted: false, error: <текст>}} читается текст отказа. */
    void captureError(HttpServletRequest request, Object body);
}
