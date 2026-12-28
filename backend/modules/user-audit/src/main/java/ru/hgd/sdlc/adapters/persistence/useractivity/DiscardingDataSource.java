package ru.hgd.sdlc.adapters.persistence.useractivity;

import com.zaxxer.hikari.HikariDataSource;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Источник соединений журнала поверх его пула. Пока хранилище не открыто (база недоступна или миграция
 * не прошла), он отказывает без обращения к базе: чтение журнала отвечает «недоступно», а запись ждёт
 * в очереди повтора писателя.
 * <p>
 * Встроенная H2 показывает другому потоку устаревшие данные, если он читает через то же
 * физическое соединение, через которое до него писал другой поток: нить писателя записала
 * событие, соединение вернулось в пул, его взял поток запроса — и не видит этой строки, пока
 * соединение живёт, хотя из любого другого соединения строка видна. События журнала пишет
 * одна нить, а читают страницы и API десятки, поэтому на H2 такие соединения после
 * транзакции выбрасываются: чтение всегда идёт через соединение, на котором никто не писал.
 * На PostgreSQL этого нет — соединения возвращаются в пул как обычно.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
final class DiscardingDataSource implements DataSource {

    private static final String UNAVAILABLE = "The activity journal store is unavailable: ";

    private final HikariDataSource pool;
    /** Встроенная база: соединение, прошедшее транзакцию, закрывается и в пул не возвращается. */
    private final boolean discardAfterTransaction;
    /** Почему хранилище недоступно; null — оно открыто. */
    private final Supplier<String> unavailable;

    @Override
    public Connection getConnection() throws SQLException {
        String reason = unavailable.get();
        if (reason != null) {
            throw new SQLException(UNAVAILABLE + reason);
        }
        Connection pooled = pool.getConnection();
        return discardAfterTransaction ? afterTransaction(pooled) : pooled;
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        String reason = unavailable.get();
        if (reason != null) {
            throw new SQLException(UNAVAILABLE + reason);
        }
        Connection pooled = pool.getConnection(username, password);
        return discardAfterTransaction ? afterTransaction(pooled) : pooled;
    }

    /** Соединение помечается при выключении автокоммита (так начинает транзакцию Spring) и выбрасывается при закрытии. */
    private Connection afterTransaction(Connection pooled) {
        AtomicBoolean transactional = new AtomicBoolean();
        return (Connection) Proxy.newProxyInstance(DiscardingDataSource.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    String name = method.getName();
                    if (args != null && args.length == 1 && name.equals("setAutoCommit")
                            && Boolean.FALSE.equals(args[0])) {
                        transactional.set(true);
                    } else if (args == null && name.equals("close") && transactional.get()) {
                        // закрываем физическое соединение, не возвращая его в пул
                        pool.evictConnection(pooled);
                        return null;
                    }
                    try {
                        return method.invoke(pooled, args);
                    } catch (InvocationTargetException ex) {
                        throw ex.getCause();
                    }
                });
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return pool.getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        pool.setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        pool.setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return pool.getLoginTimeout();
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return pool.getParentLogger();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        return pool.unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return pool.isWrapperFor(iface);
    }
}
