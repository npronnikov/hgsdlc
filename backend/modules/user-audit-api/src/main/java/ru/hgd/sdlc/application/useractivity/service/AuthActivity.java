package ru.hgd.sdlc.application.useractivity.service;

import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.List;
import java.util.Set;

/**
 * События группы входа и доступа: имена действий и кодов отказа и их известный состав. Точки захвата
 * пишут такие события только этими именами, а журнал классифицирует событие по типу, действию и коду
 * отказа ({@code details.scope}). Состав перечислен здесь, поэтому новое действие нельзя добавить,
 * не внесши его в таблицу классификации, — это проверяет тест фабрики события.
 * <p>
 * Отказ в доступе записывается под типом {@code ACCESS_DENIED} с действием маршрута, поэтому различает
 * события не действие, а стабильный код отказа.
 */
public final class AuthActivity {

    /** Вход по паролю и вход по токену внешнего провайдера — в том числе отклонённый. */
    public static final String LOGIN = "auth.login";
    /** Предъявлен токен сессии, который приложение не признало: строка сессии отсутствует. */
    public static final String SESSION_REJECTED = "auth.session.rejected";
    public static final String LOGOUT = "auth.logout";
    public static final String API_KEY_AUTHENTICATED = "api_key.authenticated";
    public static final String API_KEY_AUTHENTICATION_FAILED = "api_key.authentication_failed";

    /** Коды отказа в доступе. */
    public static final String DENIED = "access_denied";
    /** Проверка назвала недостающую роль. */
    public static final String DENIED_ROLE = "access_denied_role";
    /** Объект есть, но он в другой команде. */
    public static final String DENIED_FOREIGN_OBJECT = "access_denied_foreign_object";
    /** Запрос отброшен межсетевым экраном до аутентификации. */
    public static final String REQUEST_REJECTED = "request_rejected";
    /** Запрос без действующего входа, предъявлять которое было нечего. */
    public static final String UNAUTHENTICATED = "unauthenticated";

    /** Тип сущности отклонённого вызова внешнего гейта: его анонимный отказ — неудачная аутентификация машины. */
    public static final String EXTERNAL_GATE = "external_gate";

    /** Все (тип, действие) группы: по этому списку проверяется, что у каждого есть классификация. */
    public static final List<Event> EVENTS = List.of(
            new Event(UserActivityType.LOGIN, LOGIN),
            new Event(UserActivityType.LOGIN_FAILED, LOGIN),
            new Event(UserActivityType.LOGIN_FAILED, SESSION_REJECTED),
            new Event(UserActivityType.LOGOUT, LOGOUT),
            new Event(UserActivityType.API_KEY_USED, API_KEY_AUTHENTICATED),
            new Event(UserActivityType.API_KEY_USED, API_KEY_AUTHENTICATION_FAILED));

    /** Все коды отказа в доступе. */
    public static final Set<String> DENIAL_CODES =
            Set.of(DENIED, DENIED_ROLE, DENIED_FOREIGN_OBJECT, REQUEST_REJECTED, UNAUTHENTICATED);

    private AuthActivity() {
    }

    /** Тип и действие: одно событие журнала группы. */
    public record Event(UserActivityType type, String action) {
    }
}
