package ru.hgd.sdlc.application.useractivity.port.out;

import java.util.function.Supplier;

/**
 * Транзакция хранилища журнала — своя у журнала и отдельная от транзакций бизнес-операций: база
 * журнала может быть и другой физической базой. Вызов изнутри такой транзакции присоединяется к ней.
 */
public interface UserActivityStoreTransactions {

    /** Имя бина транзакций фоновой работы журнала (очистка): внедрение по типу без уточнения даёт транзакции записи. */
    String MAINTENANCE = "userActivityMaintenanceTransactions";

    <T> T inTransaction(Supplier<T> work);

    /** true — удаление строк идёт ролью очистки (отдельные учётные данные); false — ролью приложения, которой база может отказать. */
    default boolean purgesWithMaintenanceRole() {
        return false;
    }

    default void inTransaction(Runnable work) {
        inTransaction(() -> {
            work.run();
            return null;
        });
    }
}
