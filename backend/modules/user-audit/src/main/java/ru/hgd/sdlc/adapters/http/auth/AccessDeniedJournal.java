package ru.hgd.sdlc.adapters.http.auth;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Отказ в доступе тому, кто вошёл, — событие журнала действий. Контракт между классами журнала:
 * отказы пишутся и из обработчиков запроса, а не только из фильтров аутентификации, и журнал
 * передаёт ему отказы, о которых сообщила security-цепочка через общий порт.
 */
public interface AccessDeniedJournal {

    /**
     * @param reason      текст отказа, который получил клиент; может быть пуст
     * @param requiredRole роль, которой не хватило, или пояснение, почему она не названа; может быть null
     */
    void recordDenied(HttpServletRequest request, int status, String reason, String requiredRole);
}
