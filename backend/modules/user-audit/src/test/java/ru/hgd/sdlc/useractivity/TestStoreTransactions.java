package ru.hgd.sdlc.useractivity;

import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityStoreTransactions;

import javax.sql.DataSource;
import java.util.function.Supplier;

/** Транзакция журнала на своей базе для ручной сборки адаптеров в тестах. */
final class TestStoreTransactions implements UserActivityStoreTransactions {

    private final TransactionTemplate transactions;

    TestStoreTransactions(DataSource dataSource) {
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        return transactions.execute(status -> work.get());
    }
}
