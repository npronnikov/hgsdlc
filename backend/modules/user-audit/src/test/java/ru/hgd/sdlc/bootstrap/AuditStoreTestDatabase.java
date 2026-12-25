package ru.hgd.sdlc.bootstrap;

import javax.sql.DataSource;

/**
 * Схема журнала действий в тестовой базе — тем же запуском, что у приложения: changelog журнала и его
 * история ({@link AuditStoreConfiguration}). Помощник лежит в пакете конфигурации: запуск миграции
 * виден только своему пакету.
 */
public final class AuditStoreTestDatabase {

    private AuditStoreTestDatabase() {
    }

    /** Схема журнала действий тем же запуском, что у приложения: changelog журнала и его история. */
    public static void migrateAudit(DataSource dataSource) {
        AuditStoreConfiguration.migrate(dataSource);
    }

    /** Повторный прогон одного файла changelog журнала — для проверок миграций. */
    public static void reapplyAudit(DataSource dataSource, String changelog) {
        AuditStoreConfiguration.apply(dataSource, changelog, null);
    }
}
