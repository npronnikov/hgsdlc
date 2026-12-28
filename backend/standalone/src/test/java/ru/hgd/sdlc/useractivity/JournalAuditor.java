package ru.hgd.sdlc.useractivity;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Чтение журнала в интеграционных тестах. Контекст и данные события — кто, над чем, откуда и что изменилось —
 * открыты только аудитору, поэтому содержимое строк проверяется от его имени: администратору ответ приходит
 * с одним фактом записи ({@code masked: true}).
 * <p>
 * Учётная запись аудитора приходит из тестового профиля ({@code auditor} / {@code auditor}): создавать её
 * через API нельзя, каждое такое создание само попадает в журнал. Вход аудитора тоже оставляет событие LOGIN,
 * поэтому внутри класса токен кэшируется. Ключ — класс вместе с контекстом приложения, а не один контекст:
 * контекст с одной базой делят десятки классов, и любой из них может закончить чужую сессию.
 */
public final class JournalAuditor {

    public static final String USERNAME = "auditor";
    public static final String PASSWORD = "auditor";

    private static final Map<Class<?>, Map<Object, String>> tokens = new IdentityHashMap<>();

    private JournalAuditor() {
    }

    /**
     * @param test     класс, который входит: у каждого класса свой вход, пока сессию не прекратили
     * @param context  то, что живёт вместе с контекстом приложения (обычно {@code MockMvc}): у каждого контекста
     *                 своя база и свой токен
     * @param login    вход аудитора: запрос {@code POST /api/auth/login} с {@link #USERNAME} и {@link #PASSWORD}
     */
    public static synchronized String token(Class<?> test, Object context, Supplier<String> login) {
        Map<Object, String> byContext = tokens.computeIfAbsent(Objects.requireNonNull(test, "test"), key -> new IdentityHashMap<>());
        return byContext.computeIfAbsent(Objects.requireNonNull(context, "context"), key -> Objects.requireNonNull(login.get()));
    }

    /** Сессия аудитора прекращена или токен отозван проверкой: следующий вызов войдёт заново. */
    public static synchronized void forget(Class<?> test, Object context) {
        Map<Object, String> byContext = tokens.get(test);
        if (byContext != null) {
            byContext.remove(context);
        }
    }
}
