package ru.hgd.sdlc.adapters.rest.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import ru.hgd.sdlc.adapters.http.auth.AuthEventCoalescer;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.AttemptedLogin;
import ru.hgd.sdlc.application.useractivity.service.AuthActivity;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.Map;

/**
 * Вход, отклонённый до службы входа, — неудачная попытка входа в журнале действий. До службы, которая
 * пишет неудачные попытки, такой запрос не доходит (пустой логин или пароль, неразбираемое тело), и
 * попытка не оставляла бы следа. Все факты события решает здесь журнал: называет ли введённый логин
 * учётную запись (тогда он хранится целиком, как у службы входа), каким текстом его хранить иначе.
 * Пароль журнал только сравнивает с логином и смотрит, заполнено ли поле; в память журнала он не попадает.
 * Заполненный логин при пустом пароле — типичный случай, когда пароль ввели в поле логина: от такого
 * текста журнал хранит только диапазон длины, без первой буквы.
 * <p>
 * Класс живёт в модуле журнала, а вызывает его совет обработчиков исключений контроллера входа роли API.
 */
public final class LoginFailureJournal {

    /** Код ошибки события — тот же, что общий обработчик ошибок возвращает клиенту. */
    private static final String VALIDATION_ERROR = "validation_error";
    /** Причина отказа в сведениях события: тело не прошло проверку. */
    private static final String VALIDATION_FAILED = "validation_failed";

    /** null — журнал в этом контексте не ведётся. */
    private final UserActivityRecorder recorder;
    /** null — контекст запроса не собирается: событие уходит без адреса, агента и маршрута. */
    private final ServletRequestContextAdapter contextAdapter;
    /** null — слияние повторов не собрано в этом контексте, каждое событие пишется отдельно. */
    private final AuthEventCoalescer coalescer;
    /** null — учётные записи в этом контексте не читаются: всякий введённый логин считается без учётной записи. */
    private final UserRepository users;

    /** Для сборки контекстом: писателя или слияния повторов в урезанном контексте может не быть. */
    @Autowired
    public LoginFailureJournal(ObjectProvider<UserActivityRecorder> recorder,
                               ObjectProvider<ServletRequestContextAdapter> contextAdapter,
                               ObjectProvider<AuthEventCoalescer> coalescer,
                               ObjectProvider<UserRepository> users) {
        this(recorder.getIfAvailable(), contextAdapter.getIfAvailable(), coalescer.getIfAvailable(),
                users.getIfAvailable());
    }

    /** Ручная сборка: null — зависимости в этом контексте нет. */
    public LoginFailureJournal(UserActivityRecorder recorder, ServletRequestContextAdapter contextAdapter,
                               AuthEventCoalescer coalescer, UserRepository users) {
        this.recorder = recorder;
        this.contextAdapter = contextAdapter;
        this.coalescer = coalescer;
        this.users = users;
    }

    /**
     * Ведёт ли журнал в этом контексте: без писателя события не пишутся вовсе. Вызвавшая сторона
     * проверяет это первой — иначе она искала бы учётную запись введённого логина, которая не понадобится.
     */
    public boolean isEnabled() {
        return recorder != null;
    }

    /**
     * Пишет отклонённый запрос входа как неудачную попытку: событие строится здесь же, повторы с одного
     * адреса сливаются в окно, как у прочих отказов аутентификации.
     *
     * @param request     отклонённый запрос: адрес, агент и маршрут уходят в контекст события
     * @param status      код состояния ответа клиенту
     * @param rawLogin    логин из отклонённого тела, как его собрало связывание; null — логина нет
     * @param rawPassword пароль того же тела: только сравнивается с логином и показывает, заполнено ли поле
     */
    public void loginRejected(HttpServletRequest request, int status, String rawLogin, String rawPassword) {
        if (recorder == null) {
            return;
        }
        boolean accountExists = accountExists(rawLogin);
        // как у всякого неудачного входа: логин, который пытались предъявить, и ничего из пароля;
        // в поле логина по ошибке вводят пароль — текст без учётной записи хранится сокращённо
        String attempted = AttemptedLogin.journalForm(rawLogin, rawPassword, accountExists);
        UserActivityRecord event = UserActivityRecord.builder()
                .type(UserActivityType.LOGIN_FAILED)
                .action(AuthActivity.LOGIN)
                .userId(attempted)
                // введённый логин называет учётную запись, только если она существует: иначе самый дешёвый
                // запрос (пустой пароль) занимал бы долю бюджета слияния, приберегнутую для отказов,
                // которые действительно называют аккаунт
                .namesAccount(accountExists)
                .result(ActivityResult.DENIED)
                .errorCode(VALIDATION_ERROR)
                .details(Map.of("reason", VALIDATION_FAILED, "attempted_username", attempted))
                .context(contextAdapter == null ? null : contextAdapter.of(request, status))
                .build();
        if (coalescer == null || !coalescer.isEnabled()) {
            recorder.recordIndependent(event);
            return;
        }
        // тело не прошло проверку — пароль не проверяется, и поток таких запросов ничего не стоит
        // отправителю: с одного адреса они сливаются в окно с числом повторов
        String address = event.getContext() == null ? "" : String.valueOf(event.getContext().ip());
        coalescer.offer("login-rejected|" + address + "|" + VALIDATION_ERROR + "|" + attempted, event);
    }

    /**
     * Есть ли учётная запись с таким логином. Если проверить нельзя, считается, что её нет:
     * сокращённый логин в журнале лучше возможного пароля в нём.
     */
    private boolean accountExists(String username) {
        if (users == null || username == null || username.isBlank()) {
            return false;
        }
        try {
            return users.findByUsername(username).isPresent();
        } catch (RuntimeException lookupFailure) {
            return false;
        }
    }
}
