package ru.hgd.sdlc.adapters.http.auth;

import jakarta.servlet.Filter;

import java.util.List;

/**
 * Фильтры, которые роль добавляет в цепочку безопасности сразу за аутентификацией — в порядке списка.
 * Цепочка не знает ни их типов, ни имён бинов: в роли без расширений (worker) их в цепочке нет,
 * а расширение попадает в цепочку целиком.
 */
public interface SecurityChainExtension {

    List<Filter> afterAuthentication();
}
