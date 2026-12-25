package ru.hgd.sdlc.adapters.http.auth;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Отказ в доступе тому, кто вошёл, — событие для журнала действий. Отдельно от {@link AuthEventJournal}:
 * отказы пишутся и из обработчиков запроса, а не только из фильтров аутентификации.
 * Реализует его только журнал действий; в роли без журнала бина нет, ответ клиенту от этого не зависит.
 */
public interface AccessDeniedJournal {

    /**
     * @param reason      текст отказа, который получил клиент; может быть пуст
     * @param requiredRole роль, которой не хватило, или пояснение, почему она не названа; может быть null
     */
    void recordDenied(HttpServletRequest request, int status, String reason, String requiredRole);
}
