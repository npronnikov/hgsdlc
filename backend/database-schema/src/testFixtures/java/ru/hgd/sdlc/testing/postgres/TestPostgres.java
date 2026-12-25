package ru.hgd.sdlc.testing.postgres;

import org.testcontainers.containers.PostgreSQLContainer;

/**
 * PostgreSQL для Docker-тестов: один контейнер на тестовую JVM, каждому вызову — своя база,
 * созданная из шаблона. Для теста результат неотличим от собственного {@link PostgreSQLContainer}:
 * те же {@code getJdbcUrl()}, {@code getUsername()}, {@code getPassword()}, {@code getHost()},
 * а {@code start()} и {@code stop()} создают и удаляют базу, а не контейнер.
 *
 * <p>Контейнер останавливается вместе с сессией JUnit Platform, после последнего теста JVM.
 * Изоляция баз полная; роли и остальные объекты уровня кластера общие для всех классов этой JVM.
 */
public final class TestPostgres {

    private TestPostgres() {}

    /** Пустая база — как {@code test} у только что поднятого контейнера: схему тест строит сам. */
    public static PostgreSQLContainer<?> database() {
        return new ClonedDatabase(false);
    }

    /**
     * База с уже применённым {@code db.changelog-master}: Liquibase приложения при старте только сверяет
     * контрольные суммы. Не для проверок самой миграции — им нужна пустая база.
     *
     * <p>Шаблон выполняет и журнал изменений журнала действий ({@code db/changelog/audit/…}), который лежит
     * в модуле {@code :modules:user-audit}: вызывающему модулю он нужен в тестовом класспуте.
     */
    public static PostgreSQLContainer<?> migratedDatabase() {
        return new ClonedDatabase(true);
    }
}
