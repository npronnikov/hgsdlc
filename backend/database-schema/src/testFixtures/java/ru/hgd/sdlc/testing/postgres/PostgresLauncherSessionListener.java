package ru.hgd.sdlc.testing.postgres;

import org.junit.platform.launcher.LauncherSession;
import org.junit.platform.launcher.LauncherSessionListener;

/**
 * Останавливает общий контейнер PostgreSQL после последнего теста JVM, не дожидаясь shutdown-хука:
 * при снятии воркера Gradle контейнеры уже должны быть удалены. Регистрируется через ServiceLoader.
 */
public final class PostgresLauncherSessionListener implements LauncherSessionListener {

    @Override
    public void launcherSessionClosed(LauncherSession session) {
        SharedPostgresServer.stopIfStarted();
    }
}
