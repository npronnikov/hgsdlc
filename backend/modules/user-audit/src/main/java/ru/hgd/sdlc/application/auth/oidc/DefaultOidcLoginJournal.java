package ru.hgd.sdlc.application.auth.oidc;

import org.springframework.security.oauth2.jwt.Jwt;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.AuthActivity;
import ru.hgd.sdlc.application.useractivity.service.JournalFingerprint;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/**
 * Журнал входа через внешнего провайдера — реализация {@link OidcLoginJournal} модуля журнала действий:
 * результат входа по токену провайдера знает только security-цепочка.
 * <p>
 * Отпечатки токена и субъекта считает общий держатель отпечатков журнала ({@code CredentialFingerprint}):
 * сборка передаёт его методы, ключ задаётся журналу один раз — журнал входа не читает ключ цепочки
 * и своего ключа не держит. Отпечаток токена здесь тот же, что у предъявленного и отвергнутого токена
 * в событиях цепочки безопасности: один токен узнаётся по всем записям.
 */
public class DefaultOidcLoginJournal implements OidcLoginJournal {

    /** Сколько знаков отпечатка различают токены и субъекты: 64 бита не смешают два значения. */
    static final int FINGERPRINT_HEX = 16;
    /** Назначение отпечатков субъекта и токена: одно значение под другим назначением даёт другой отпечаток. */
    private static final String SUBJECT_PURPOSE = "oidc.subject";
    private static final String TOKEN_PURPOSE = "credential.token";
    /** Способ входа, который пишут все события входа по токену внешнего провайдера. */
    static final String AUTH_METHOD = "oidc";

    private final UserActivityRecorder recorder;
    /** Отпечаток токена из общего держателя: им запоминается вход и обозначается его сессия. */
    private final UnaryOperator<String> tokenFingerprint;
    /** Отпечаток субъекта внешней личности оттуда же. */
    private final UnaryOperator<String> subjectFingerprint;
    private final Map<String, SeenToken> loginsByToken = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();

    /** Журнал без сборки: отпечатки с ключом процесса — так же считает держатель, которому ключ цепочки не задан. */
    public DefaultOidcLoginJournal(UserActivityRecorder recorder) {
        this(recorder, DefaultOidcLoginJournal::tokenFingerprint, DefaultOidcLoginJournal::fingerprint);
    }

    /**
     * @param tokenFingerprint   отпечаток токена — общий держатель отпечатков журнала
     * @param subjectFingerprint отпечаток субъекта внешней личности — тот же держатель
     */
    public DefaultOidcLoginJournal(UserActivityRecorder recorder, UnaryOperator<String> tokenFingerprint,
                                   UnaryOperator<String> subjectFingerprint) {
        this.recorder = recorder;
        this.tokenFingerprint = tokenFingerprint;
        this.subjectFingerprint = subjectFingerprint;
    }

    @Override
    public boolean firstRequest(Jwt jwt) {
        Instant now = Instant.now();
        String fingerprint = tokenFingerprint.apply(jwt.getTokenValue());
        // проверка и запоминание — одним шагом: параллельные первые запросы одного токена записывают один вход
        SeenToken seen = loginsByToken.putIfAbsent(fingerprint, new SeenToken(now, sequence.incrementAndGet()));
        if (seen == null) {
            if (loginsByToken.size() > AuditJournalDefaults.Oidc.MAX_TRACKED_TOKENS) {
                // вытесняется токен, который дольше всех не встречался, а не все сразу: очистка целиком
                // повторно записывала вход каждого действующего токена
                loginsByToken.entrySet().stream()
                        .min(Map.Entry.comparingByValue(SeenToken.OLDEST_FIRST))
                        .map(Map.Entry::getKey)
                        .filter(oldest -> !oldest.equals(fingerprint))
                        .ifPresent(loginsByToken::remove);
            }
            return true;
        }
        // повтор: токен уже записан как вход — в том числе с истёкшим сроком, который декодер ещё
        // принимает в пределах сдвига часов. Новым входом тот же токен стать не может: иначе каждый
        // запрос последних секунд его жизни оставлял бы строку входа. Встреча обновляет давность токена.
        loginsByToken.replace(fingerprint, seen, new SeenToken(now, sequence.incrementAndGet()));
        return false;
    }

    @Override
    public void loggedIn(User user, Jwt jwt, boolean roleFromToken) {
        if (firstRequest(jwt)) {
            loggedIn(user, jwt, roleFromToken, null);
        }
    }

    @Override
    public void loggedIn(User user, Jwt jwt, boolean roleFromToken, ActivityRequestContext context) {
        String fingerprint = tokenFingerprint.apply(jwt.getTokenValue());
        Map<String, Object> details = new LinkedHashMap<>();
        if (jwt.getExpiresAt() != null) {
            details.put("token_expires_at", jwt.getExpiresAt().toString());
        }
        details.put("issuer", jwt.getClaimAsString("iss"));
        // роль, с которой работает этот запрос: клеймы токена перекрывают роль базы, и в журнале видно,
        // когда полномочия пришло откуда-то кроме назначенного администратором
        GlobalRole role = user.getGlobalRole();
        details.put("effective_global_role", role == null ? null : role.name());
        details.put("role_source", roleFromToken ? "token" : "database");
        // идентификатор события выводится из отпечатка токена, а отпечаток — из ключа, производного от ключа
        // цепочки журнала. Когда ключ цепочки задан, отпечаток один у всех узлов и после перезапуска: вход по
        // токену записывается один раз где угодно — повтор с тем же идентификатором хранилище отбрасывает,
        // и память о встречавшихся токенах лишь экономит запись, а не обеспечивает единственность. Без ключа
        // цепочки отпечаток считается ключом процесса: идентификатор у каждого узла и у каждого запуска свой,
        // хранилище повторы между ними не отбрасывает, и единственность держится только памятью о токенах —
        // в пределах одного процесса
        recorder.record(UserActivityRecord.builder()
                .id(UUID.nameUUIDFromBytes((AuthActivity.LOGIN + ":" + AUTH_METHOD + ":" + fingerprint)
                        .getBytes(StandardCharsets.UTF_8)))
                .type(UserActivityType.LOGIN)
                .action(AuthActivity.LOGIN)
                .userId(user.getUsername())
                .displayName(user.getDisplayName())
                .authMethod(AUTH_METHOD)
                .entityType("auth_session")
                .entityId(fingerprint)
                .details(details)
                .context(context)
                .build());
    }

    /** Токен, уже записанный как вход: когда впервые и в каком порядке — порядок и решает, кого вытеснять. */
    private record SeenToken(Instant seenAt, long order) {
        static final Comparator<SeenToken> OLDEST_FIRST =
                Comparator.comparing(SeenToken::seenAt).thenComparingLong(SeenToken::order);
    }

    /** Отпечаток субъекта с ключом процесса — тем же назначением и длиной, что у общего держателя отпечатков. */
    static String fingerprint(String value) {
        return JournalFingerprint.processLocal().hex(SUBJECT_PURPOSE, value, FINGERPRINT_HEX);
    }

    /** Отпечаток самого токена с ключом процесса: им запоминается вход несобранного журнала. */
    static String tokenFingerprint(String token) {
        return JournalFingerprint.processLocal().hex(TOKEN_PURPOSE, token, FINGERPRINT_HEX);
    }
}
