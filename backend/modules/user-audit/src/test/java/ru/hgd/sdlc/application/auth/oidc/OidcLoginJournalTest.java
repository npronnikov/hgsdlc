package ru.hgd.sdlc.application.auth.oidc;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.oauth2.jwt.Jwt;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

class OidcLoginJournalTest {

    private static final String ISSUER = "https://idp.example/realms/sigma";

    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final DefaultOidcLoginJournal journal = new DefaultOidcLoginJournal(recorder);

    private static User user() {
        return user(GlobalRole.ADMIN);
    }

    private static User user(GlobalRole role) {
        return User.builder().id(UUID.randomUUID()).username("oidc-user").displayName("Oidc User").globalRole(role)
                .enabled(true).createdAt(Instant.now()).build();
    }

    private static Jwt token(String value, Instant expiresAt) {
        return new Jwt(value, Instant.now().minusSeconds(60), expiresAt, Map.of("alg", "RS256"),
                Map.of("iss", ISSUER, "sub", "subject-1"));
    }

    private static String tokenValue() {
        return "header-" + UUID.randomUUID() + ".payload.signature";
    }

    @Test
    void sameTokenIsOneLoginEvenInsideTheSkewAfterItsExpiry() {
        User user = user();
        Instant expiresAt = Instant.now().plusSeconds(600);
        String value = tokenValue();

        journal.loggedIn(user, token(value, expiresAt), true);
        journal.loggedIn(user, token(value, expiresAt), true);
        // другой токен того же человека — новый вход
        journal.loggedIn(user, token(tokenValue(), expiresAt), true);
        // срок только что истёк, и декодер ещё принимает токен: это не новый вход, иначе последние секунды
        // жизни токена оставляли бы строку на каждый запрос
        journal.loggedIn(user, token(value, Instant.now().minusSeconds(1)), true);

        List<UserActivityRecord> events = logins(2);
        assertThat(events).allSatisfy(event -> {
            assertThat(event.getType()).isEqualTo(UserActivityType.LOGIN);
            assertThat(event.getAction()).isEqualTo("auth.login");
            assertThat(event.getUserId()).isEqualTo("oidc-user");
            assertThat(event.getDisplayName()).isEqualTo("Oidc User");
        });
        assertThat(events.get(0).getDetails()).containsEntry("token_expires_at", expiresAt.toString());
        // сам токен в событии нет
        assertThat(events.toString()).doesNotContain("payload.signature");
    }

    // фильтр запоминает токен до обработки запроса (параллельные запросы интерфейса не дают вторую строку),
    // а событие пишет после неё — с настоящим кодом ответа: первый запрос с токеном мог получить и 403
    @Test
    void tokenIsClaimedBeforeTheRequestAndTheLoginCarriesTheRealResponseStatus() {
        String value = tokenValue();
        Jwt jwt = token(value, Instant.now().plusSeconds(600));

        assertThat(journal.firstRequest(jwt)).isTrue();
        assertThat(journal.firstRequest(jwt)).isFalse();

        journal.loggedIn(user(), jwt, true, new ActivityRequestContext("203.0.113.5", "UA/1", "GET", "/api/runs",
                "req-1", 403, null, "oidc", null));

        UserActivityRecord login = logins(1).getFirst();
        assertThat(login.getContext().statusCode()).isEqualTo(403);
        assertThat(login.getContext().requestId()).isEqualTo("req-1");
        assertThat(login.getEntityId()).isEqualTo(DefaultOidcLoginJournal.tokenFingerprint(value));
        assertThat(login.getAuthMethod()).isEqualTo("oidc");
    }

    // способ входа и сессия: вход по провайдеру отличим от входа по паролю, сессией служит отпечаток токена
    @Test
    void providerLoginIsWrittenAsOidcWithTheTokenFingerprintAsItsSession() {
        String value = tokenValue();

        journal.loggedIn(user(), token(value, Instant.now().plusSeconds(600)), true);

        UserActivityRecord login = logins(1).getFirst();
        assertThat(login.getAuthMethod()).isEqualTo("oidc");
        assertThat(login.getEntityType()).isEqualTo("auth_session");
        assertThat(login.getEntityId()).isEqualTo(DefaultOidcLoginJournal.tokenFingerprint(value)).hasSize(16).matches("[0-9a-f]{16}");
        assertThat(login.getDetails()).containsEntry("issuer", ISSUER);
        assertThat(login.toString()).doesNotContain("payload.signature");
    }

    @Test
    void loginNamesTheEffectiveRoleAndWhereItComesFrom() {
        journal.loggedIn(user(GlobalRole.ADMIN), token(tokenValue(), Instant.now().plusSeconds(600)), true);
        journal.loggedIn(user(GlobalRole.FLOW_CONFIGURATOR), token(tokenValue(), Instant.now().plusSeconds(600)), false);
        journal.loggedIn(user(null), token(tokenValue(), Instant.now().plusSeconds(600)), true);

        List<UserActivityRecord> logins = logins(3);
        // роль токена перекрыла роль базы
        assertThat(logins.get(0).getDetails()).containsEntry("effective_global_role", "ADMIN").containsEntry("role_source", "token");
        // ролевых клеймов в токене нет — действует роль базы
        assertThat(logins.get(1).getDetails()).containsEntry("effective_global_role", "FLOW_CONFIGURATOR")
                .containsEntry("role_source", "database");
        // токен отозвал все роли: полномочий нет, и источник говорит об этом
        assertThat(logins.get(2).getDetails()).containsKey("effective_global_role").containsEntry("role_source", "token");
        assertThat(logins.get(2).getDetails().get("effective_global_role")).isNull();
    }

    // встреченный недавно токен не вытесняется раньше того, который дольше не встречался
    @Test
    void tokenInUseIsNotEvictedBeforeTheOneSeenLongestAgo() {
        String inUse = tokenValue();
        String idle = tokenValue();
        Instant expiresAt = Instant.now().plusSeconds(600);
        journal.loggedIn(user(), token(inUse, expiresAt), true);
        journal.loggedIn(user(), token(idle, expiresAt), true);
        for (int i = 2; i < AuditJournalDefaults.Oidc.MAX_TRACKED_TOKENS; i++) {
            journal.loggedIn(user(), token(tokenValue(), expiresAt), true);
        }
        assertThat(journal.firstRequest(token(inUse, expiresAt))).isFalse();
        // предел достигнут; следующий токен вытесняет тот, что дольше всех не встречался
        journal.loggedIn(user(), token(tokenValue(), expiresAt), true);
        int recorded = logins(AuditJournalDefaults.Oidc.MAX_TRACKED_TOKENS + 1).size();

        journal.loggedIn(user(), token(inUse, expiresAt), true);
        journal.loggedIn(user(), token(idle, expiresAt), true);

        // токен в использовании по-прежнему внутри окна, а давно не встречавшийся записан снова
        assertThat(logins(recorded + 1)).hasSize(recorded + 1);
        assertThat(logins(recorded + 1).getLast().getEntityId()).isEqualTo(DefaultOidcLoginJournal.tokenFingerprint(idle));
    }

    // предел отслеживаемых токенов: вытесняется самый давний, а не все сразу
    @Test
    void oldestTokenIsEvictedWhenTrackingIsFull() {
        String first = tokenValue();
        Instant expiresAt = Instant.now().plusSeconds(600);
        journal.loggedIn(user(), token(first, expiresAt), true);
        for (int i = 1; i < AuditJournalDefaults.Oidc.MAX_TRACKED_TOKENS; i++) {
            journal.loggedIn(user(), token(tokenValue(), expiresAt), true);
        }
        // предел достигнут; следующий токен вытесняет самый давний
        String last = tokenValue();
        journal.loggedIn(user(), token(last, expiresAt), true);
        int recorded = logins(AuditJournalDefaults.Oidc.MAX_TRACKED_TOKENS + 1).size();

        journal.loggedIn(user(), token(last, expiresAt), true);
        journal.loggedIn(user(), token(first, expiresAt), true);

        // самый давний токен забыт и записан снова; последний — по-прежнему внутри окна
        assertThat(logins(recorded + 1)).hasSize(recorded + 1);
        assertThat(logins(recorded + 1).getLast().getEntityId()).isEqualTo(DefaultOidcLoginJournal.tokenFingerprint(first));
    }

    private List<UserActivityRecord> logins(int count) {
        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(count)).record(events.capture());
        return events.getAllValues();
    }

}
