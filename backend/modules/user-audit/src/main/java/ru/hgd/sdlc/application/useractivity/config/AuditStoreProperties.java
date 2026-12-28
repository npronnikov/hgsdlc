package ru.hgd.sdlc.application.useractivity.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Подключение журнала действий к его базе — отдельное от подключений бизнес-операций. По умолчанию
 * журнал живёт в той же базе, что и платформа (схема {@code audit}); заданный адрес переносит его
 * на отдельную физическую базу. Пока учётные данные не заданы, берутся от подключения платформы.
 * Адрес, имя и пароль приходят переменными окружения {@code USER_AUDIT_DB_URL}, {@code USER_AUDIT_DB_USERNAME},
 * {@code USER_AUDIT_DB_PASSWORD} (и {@code USER_AUDIT_DB_DRIVER_CLASS_NAME}); удаление строк идёт отдельной
 * ролью очистки — {@code user-audit.store.maintenance-*} ниже.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "user-audit.store")
public class AuditStoreProperties {

    /** Наибольшее число подключений журнала: писатель, очистка и читатели страницы. */
    static final int DEFAULT_MAXIMUM_POOL_SIZE = 8;
    /** Ожидание подключения из пула журнала: дольше страница журнала не должна ждать ответа. */
    static final long DEFAULT_CONNECTION_TIMEOUT_MILLIS = 5_000;

    /** Адрес базы журнала; пусто — база платформы. */
    private String url;
    /** Имя пользователя базы журнала; пусто — как у платформы. */
    private String username;
    /** Пароль базы журнала; пусто — как у платформы. */
    private String password;

    /**
     * Адрес базы роли очистки — те же таблицы журнала под учётной записью, которой дано удалять строки
     * (переменная окружения {@code USER_AUDIT_DB_MAINTENANCE_URL}). Роли приложения удаление не дано. Пусто —
     * роли очистки нет: удаление идёт ролью приложения, и база может ему отказать.
     */
    private String maintenanceUrl;
    /** Имя пользователя роли очистки ({@code USER_AUDIT_DB_MAINTENANCE_USERNAME}); обязательно, когда задан адрес. */
    private String maintenanceUsername;
    /** Пароль роли очистки ({@code USER_AUDIT_DB_MAINTENANCE_PASSWORD}). */
    private String maintenancePassword;
    /** Класс драйвера базы журнала; пусто — как у платформы. */
    private String driverClassName;
    private int maximumPoolSize = DEFAULT_MAXIMUM_POOL_SIZE;
    private long connectionTimeoutMillis = DEFAULT_CONNECTION_TIMEOUT_MILLIS;
    /** Предел одного обращения к базе журнала: запрос или соединение дольше этого обрывается ошибкой. */
    static final long DEFAULT_QUERY_TIMEOUT_MILLIS = 5_000;
    /** Предел одного обращения к базе журнала: батч писателя дольше этого не ждёт ответа. */
    private long queryTimeoutMillis = DEFAULT_QUERY_TIMEOUT_MILLIS;
    /** Предел запроса читателя — страницы, поиска и подсчёта: дольше страница журнала не ждёт ответа. */
    static final long DEFAULT_READ_TIMEOUT_MILLIS = AuditJournalDefaults.Store.READ_TIMEOUT_MILLIS;
    private long readTimeoutMillis = DEFAULT_READ_TIMEOUT_MILLIS;
    /**
     * Предел соединения фоновой работы — очистки, аренды: их агрегаты читают
     * всю таблицу, и на большом журнале короткий предел записи отменял бы их.
     */
    static final long DEFAULT_MAINTENANCE_TIMEOUT_MILLIS = 900_000;
    private long maintenanceTimeoutMillis = DEFAULT_MAINTENANCE_TIMEOUT_MILLIS;
}
