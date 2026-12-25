package ru.hgd.sdlc.adapters.http.auth;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/** Окно слияния: событие, открывшее окно, пишется сразу, повторы считаются и дописываются, когда окно закрылось. */
class AuthEventCoalescerTest {

    private static final int WINDOW_SECONDS = 60;

    private final SettableClock clock = new SettableClock();
    private final List<UserActivityRecord> written = new ArrayList<>();
    private final AuthEventCoalescer coalescer = new AuthEventCoalescer(WINDOW_SECONDS, clock, written::add);

    @Test
    void firstEventIsWrittenAtOnceAndTheRepeatsOfTheWindowAreCounted() {
        offer("key", "first");
        clock.advance(Duration.ofSeconds(10));
        offer("key", "repeat-1");
        clock.advance(Duration.ofSeconds(10));
        offer("key", "repeat-2");
        offer("key", "repeat-3");

        // открытое окно: записано только событие, которое его открыло
        assertThat(written).hasSize(1);
        assertThat(written.getFirst().getUserId()).isEqualTo("first");
        assertThat(written.getFirst().getCoalesceCount()).isEqualTo(1);
        assertThat(written.getFirst().getDetails()).containsEntry("requests_in_window", 1);

        clock.advance(Duration.ofSeconds(WINDOW_SECONDS));
        coalescer.sweep();

        // окно закрылось: его повторы — одним событием с их числом и временем первого и последнего
        assertThat(written).hasSize(2);
        UserActivityRecord repeats = written.get(1);
        assertThat(repeats.getUserId()).isEqualTo("first");
        assertThat(repeats.getCoalesceCount()).isEqualTo(3);
        assertThat(repeats.getDetails()).containsEntry("requests_in_window", 3)
                .containsEntry("repeats", true)
                .containsEntry("first_request_at", clock.at(Duration.ofSeconds(10)).toString())
                .containsEntry("last_request_at", clock.at(Duration.ofSeconds(20)).toString());
        // сумма событий окна сходится с числом запросов
        assertThat(written.stream().mapToInt(UserActivityRecord::getCoalesceCount).sum()).isEqualTo(4);
        // записанное окно больше не помнит повторов
        coalescer.sweep();
        assertThat(written).hasSize(2);
    }

    @Test
    void windowThatSawNoRepeatsLeavesNothingBehind() {
        offer("key", "first");
        clock.advance(Duration.ofSeconds(WINDOW_SECONDS + 1));
        coalescer.sweep();

        assertThat(written).hasSize(1);
        assertThat(coalescer.trackedKeys()).isZero();
    }

    // окно закрылось, а проверка ещё не пришла: не записанные повторы уходят вместе с новым событием
    @Test
    void requestAfterTheWindowWritesTheLeftoverRepeatsAndItself() {
        offer("key", "first");
        offer("key", "repeat");
        clock.advance(Duration.ofSeconds(WINDOW_SECONDS + 1));

        offer("key", "second-window");

        assertThat(written).extracting(UserActivityRecord::getUserId).containsExactly("first", "first", "second-window");
        assertThat(written.get(1).getCoalesceCount()).isEqualTo(1);
        assertThat(written.get(1).getDetails()).containsEntry("repeats", true);
        // новое окно начинается с события, которое его открыло, — без повторов прошлого
        assertThat(written.get(2).getCoalesceCount()).isEqualTo(1);
        assertThat(written.get(2).getDetails()).containsEntry("requests_in_window", 1).doesNotContainKey("repeats");
        assertThat(written.stream().mapToInt(UserActivityRecord::getCoalesceCount).sum()).isEqualTo(3);
    }

    @Test
    void requestInsideTheWindowAfterTheSweepIsStillARepeat() {
        offer("key", "first");
        offer("key", "repeat");
        // проверка до конца окна окно не трогает: оно ещё может накопить повторы
        coalescer.sweep();
        offer("key", "repeat-2");
        clock.advance(Duration.ofSeconds(WINDOW_SECONDS + 1));
        coalescer.sweep();

        assertThat(written).hasSize(2);
        assertThat(written.get(1).getCoalesceCount()).isEqualTo(2);
    }

    @Test
    void differentKeysDoNotAffectEachOther() {
        offer("key-a", "a");
        offer("key-b", "b");
        offer("key-a", "a-repeat");
        clock.advance(Duration.ofSeconds(WINDOW_SECONDS + 1));
        coalescer.sweep();

        assertThat(written).extracting(UserActivityRecord::getUserId).containsExactly("a", "b", "a");
        assertThat(written.get(2).getCoalesceCount()).isEqualTo(1);
    }

    @Test
    void detailsOfTheCapturePointAreKeptUnderTheWindowFacts() {
        coalescer.offer("key", UserActivityRecord.builder().type(UserActivityType.API_KEY_USED)
                .action("api_key.authenticated").userId("alice")
                .details(Map.of("path", "/api/external/v1/runs/launch")).build());

        assertThat(written.getFirst().getDetails()).containsEntry("path", "/api/external/v1/runs/launch")
                .containsEntry("first_request_at", written.getFirst().getDetails().get("last_request_at"));
    }

    @Test
    void aNewKeyBeyondTheLimitFoldsIntoAnOverflowWindowInsteadOfEvicting() {
        for (int i = 0; i < AuditJournalDefaults.Coalescing.MAX_TRACKED_KEYS; i++) {
            offer("key-" + i, "event-" + i);
        }
        assertThat(coalescer.trackedKeys()).isEqualTo(AuditJournalDefaults.Coalescing.MAX_TRACKED_KEYS);
        int before = written.size();

        // новому ключу сверх предела — окно переполнения; открытое окно старого ключа не вытесняется
        offer("key-new", "new");
        offer("key-newer", "newer");
        assertThat(coalescer.trackedKeys()).isEqualTo(AuditJournalDefaults.Coalescing.MAX_TRACKED_KEYS + 1);
        assertThat(written).hasSize(before + 1);
        assertThat(written.getLast().getDetails()).containsEntry(AuthEventCoalescer.OVERFLOW, true);
        // самый первый ключ не забыт: его повтор по-прежнему сливается, а не пишется новой строкой
        offer("key-0", "event-0");
        assertThat(written).hasSize(before + 1);
        coalescer.flush();
        // повтор первого ключа дописан его же окном: две записи первого ключа, во второй — число его повторов
        List<UserActivityRecord> firstKey = written.stream().filter(event -> "event-0".equals(event.getUserId())).toList();
        assertThat(firstKey).hasSize(2);
        assertThat(firstKey.get(1).getDetails()).containsEntry(AuthEventCoalescer.REQUESTS_IN_WINDOW, 1)
                .containsEntry(AuthEventCoalescer.REPEATS, true);
    }

    @Test
    void rejectedCredentialsHaveTheirOwnLowerLimitAndOverflowByReason() {
        for (int i = 0; i < AuditJournalDefaults.Coalescing.MAX_IDENTIFIED_REJECTION_KEYS; i++) {
            coalescer.offer("rejected|" + i, identified("10.0.0." + (i % 250 + 1), "wrong_password", "user-" + i));
        }
        assertThat(written).hasSize(AuditJournalDefaults.Coalescing.MAX_IDENTIFIED_REJECTION_KEYS);

        // следующий отказ с названной учётной записью — повтор в окне переполнения, новой строки нет
        coalescer.offer("rejected|" + AuditJournalDefaults.Coalescing.MAX_IDENTIFIED_REJECTION_KEYS, identified("10.0.0.1", "wrong_password", "one-more"));
        coalescer.offer("rejected|beyond", identified("10.0.0.1", "wrong_password", "and-another"));
        assertThat(written).hasSize(AuditJournalDefaults.Coalescing.MAX_IDENTIFIED_REJECTION_KEYS + 1);
        UserActivityRecord overflow = written.getLast();
        assertThat(overflow.getDetails()).containsEntry(AuthEventCoalescer.OVERFLOW, true);
        assertThat(overflow.getContext().ip()).isEqualTo("10.0.0.1");
        // другая причина — своё окно переполнения
        coalescer.offer("rejected|reason", identified("10.0.0.1", "account_disabled", "elsehow"));
        assertThat(written).hasSize(AuditJournalDefaults.Coalescing.MAX_IDENTIFIED_REJECTION_KEYS + 2);

        // когда окна закрываются, предел освобождается: следующий ключ снова получает собственное окно
        clock.advance(Duration.ofSeconds(WINDOW_SECONDS));
        coalescer.sweep();
        assertThat(coalescer.trackedKeys()).isZero();
        coalescer.offer("rejected|fresh", identified("10.0.0.1", "wrong_password", "after-the-window"));
        assertThat(written.getLast().getDetails()).doesNotContainKey(AuthEventCoalescer.OVERFLOW);
    }

    /** Один адрес не занимает весь анонимный бюджет: после 16 разных ключей его корзина льётся в переполнение. */
    @Test
    void anonymousRejectionsAreCappedPerAddressBucket() {
        for (int i = 0; i < AuditJournalDefaults.Coalescing.MAX_ANONYMOUS_KEYS_PER_BUCKET + 20; i++) {
            coalescer.offer("anonymous|" + i, rejection("10.0.0.1", "invalid_token", "presented-" + i));
        }
        long own = written.stream().filter(event -> !Boolean.TRUE.equals(event.getDetails().get(AuthEventCoalescer.OVERFLOW))).count();
        assertThat(own).isEqualTo(AuditJournalDefaults.Coalescing.MAX_ANONYMOUS_KEYS_PER_BUCKET);
        assertThat(written.stream().filter(event -> Boolean.TRUE.equals(event.getDetails().get(AuthEventCoalescer.OVERFLOW)))).hasSize(1);
    }

    /** Поток анонимного мусора не лишил журнал отказов с названной учётной записью: у тех своя доля бюджета. */
    @Test
    void identifiedRejectionsKeepTheirShareOfTheBudgetUnderAnonymousFlood() {
        for (int i = 0; i < 4_000; i++) {
            coalescer.offer("anonymous|" + i, rejection("2001:db8:" + (i >> 16) + "::" + i, "invalid_token", "rot-" + i));
        }
        int before = written.size();
        coalescer.offer("identified|victim", identified("10.9.9.9", "wrong_password", "victim.admin"));

        assertThat(written).hasSize(before + 1);
        UserActivityRecord victim = written.getLast();
        assertThat(victim.getUserId()).isEqualTo("victim.admin");
        assertThat(victim.getDetails()).doesNotContainKey(AuthEventCoalescer.OVERFLOW);
        // перебор адресов не плодит окна: их число ограничено бюджетом и корзинами
        assertThat(coalescer.trackedKeys()).isLessThanOrEqualTo(AuditJournalDefaults.Coalescing.MAX_REJECTION_KEYS
                + AuditJournalDefaults.Coalescing.OVERFLOW_ADDRESS_BUCKETS + 1);
    }

    /**
     * Имя действия выбирает клиент (метод запроса, которым отклонён запрос): перебор действий не умножает
     * ни строки журнала, ни окна — сверх доли корзины всё сливается в одно окно переполнения.
     */
    @Test
    void clientChosenActionDoesNotMultiplyOverflowWindows() {
        for (int i = 0; i < 600; i++) {
            coalescer.offer("request-rejected|" + i, rejectedByTheFirewall("10.0.0.1", "http.x" + i));
        }

        long own = written.stream().filter(event -> !Boolean.TRUE.equals(event.getDetails().get(AuthEventCoalescer.OVERFLOW))).count();
        assertThat(own).isEqualTo(AuditJournalDefaults.Coalescing.MAX_ANONYMOUS_KEYS_PER_BUCKET);
        List<UserActivityRecord> overflow = written.stream()
                .filter(event -> Boolean.TRUE.equals(event.getDetails().get(AuthEventCoalescer.OVERFLOW))).toList();
        assertThat(overflow).hasSize(1);
        assertThat(overflow.getFirst().getAction()).isEqualTo("http.x" + AuditJournalDefaults.Coalescing.MAX_ANONYMOUS_KEYS_PER_BUCKET);
        assertThat(coalescer.trackedKeys()).isEqualTo(AuditJournalDefaults.Coalescing.MAX_ANONYMOUS_KEYS_PER_BUCKET + 1);
    }

    /** Сами окна переполнения тоже ограничены: когда их предел исчерпан, остаётся одно окно на корзину адреса. */
    @Test
    void overflowWindowsThemselvesAreCapped() {
        for (int i = 0; i < 600; i++) {
            coalescer.offer("anonymous|" + i, rejection("10.0.0.1", "code-" + i, "presented-" + i));
        }

        int expected = AuditJournalDefaults.Coalescing.MAX_ANONYMOUS_KEYS_PER_BUCKET + AuditJournalDefaults.Coalescing.MAX_OVERFLOW_WINDOWS + 1;
        assertThat(written).hasSize(expected);
        assertThat(coalescer.trackedKeys()).isEqualTo(expected);
        UserActivityRecord lastResort = written.getLast();
        assertThat(lastResort.getErrorCode()).isEqualTo("code-" + (expected - 1));
    }

    /**
     * Событие без имени актёра — анонимное: поток самых дешёвых запросов (пустой логин или пароль)
     * ограничен долей корзины адреса и не занимает бюджет отказов, которые действительно называют аккаунт.
     */
    @Test
    void eventsWithoutAnAccountAreAnonymousEvenWhenTheAccountFieldIsSet() {
        for (int i = 0; i < 4_000; i++) {
            String address = "2001:db8:" + (i >> 16) + "::" + i;
            coalescer.offer("login-rejected|" + address + "|validation_error|" + (i % 7),
                    identified(address, "validation_error", i % 2 == 0 ? "" : "   "));
        }
        int before = written.size();
        coalescer.offer("identified|victim", identified("10.9.9.9", "wrong_password", "victim.admin"));

        assertThat(written).hasSize(before + 1);
        assertThat(written.getLast().getDetails()).doesNotContainKey(AuthEventCoalescer.OVERFLOW);
        assertThat(written.getLast().getUserId()).isEqualTo("victim.admin");
        assertThat(coalescer.trackedKeys()).isLessThanOrEqualTo(AuditJournalDefaults.Coalescing.MAX_REJECTION_KEYS
                + AuditJournalDefaults.Coalescing.OVERFLOW_ADDRESS_BUCKETS + 1);
    }

    /**
     * Вход, отклонённый до службы, с логином, который не называет учётной записи: в событии он стоит
     * в поле актёра, но точка захвата сказала, что аккаунта нет, — и бюджет именованных отказов цел.
     */
    @Test
    void loginRejectedBeforeTheServiceWithAnUnknownLoginDoesNotTakeTheIdentifiedShare() {
        for (int i = 0; i < 4_000; i++) {
            String address = "2001:db8:" + (i >> 16) + "::" + i;
            coalescer.offer("login-rejected|" + address + "|validation_error|" + (i % 7),
                    identified(address, "validation_error", "[unrecognized login, 17-32 chars]").toBuilder()
                            .namesAccount(false).build());
        }
        int before = written.size();
        coalescer.offer("identified|victim", identified("10.9.9.9", "wrong_password", "victim.admin"));

        assertThat(written).hasSize(before + 1);
        assertThat(written.getLast().getDetails()).doesNotContainKey(AuthEventCoalescer.OVERFLOW);
        assertThat(written.getLast().getUserId()).isEqualTo("victim.admin");
    }

    private static UserActivityRecord rejectedByTheFirewall(String ip, String action) {
        return UserActivityRecord.builder().type(UserActivityType.ACCESS_DENIED).action(action)
                .userId(UserActivityRecord.ANONYMOUS).result(ActivityResult.DENIED).errorCode("request_rejected")
                .context(new ActivityRequestContext(ip, "JUnit/1", "X1", "/api/projects", "req", 400)).build();
    }

    private static UserActivityRecord identified(String ip, String errorCode, String account) {
        return UserActivityRecord.builder().type(UserActivityType.LOGIN_FAILED).action("auth.login")
                .userId(account).result(ActivityResult.FAILURE).errorCode(errorCode)
                .context(new ActivityRequestContext(ip, "JUnit/1", "POST", "/api/auth/login", "req", 401)).build();
    }

    private static UserActivityRecord rejection(String ip, String errorCode, String fingerprint) {
        return UserActivityRecord.builder().type(UserActivityType.LOGIN_FAILED).action("auth.login")
                .userId(UserActivityRecord.ANONYMOUS).result(ActivityResult.FAILURE).errorCode(errorCode)
                .details(Map.of("token_fingerprint", fingerprint))
                .context(new ActivityRequestContext(ip, "JUnit/1", "GET", "/api/projects", "req", 401)).build();
    }

    @Test
    void flushWritesTheRepeatsOfOpenWindowsToo() {
        offer("key", "first");
        offer("key", "repeat");

        coalescer.flush();

        assertThat(written).hasSize(2);
        assertThat(written.get(1).getCoalesceCount()).isEqualTo(1);
        assertThat(coalescer.trackedKeys()).isZero();
    }

    @Test
    void withoutAJournalNothingIsWrittenOrRemembered() {
        AuthEventCoalescer disabled = new AuthEventCoalescer(WINDOW_SECONDS);

        offer(disabled, "key", "first");
        offer(disabled, "key", "repeat");
        disabled.flush();

        assertThat(disabled.isEnabled()).isFalse();
        assertThat(disabled.trackedKeys()).isZero();
        assertThat(written).isEmpty();
    }

    @Test
    void failureOfTheJournalDoesNotStopTheNextEvent() {
        List<String> attempts = new ArrayList<>();
        Consumer<UserActivityRecord> flaky = record -> {
            attempts.add(record.getUserId());
            if ("first".equals(record.getUserId())) {
                throw new IllegalStateException("journal is down");
            }
            written.add(record);
        };
        AuthEventCoalescer coalescer = new AuthEventCoalescer(WINDOW_SECONDS, clock, flaky);

        assertThatCode(() -> {
            offer(coalescer, "key", "first");
            offer(coalescer, "key", "repeat");
            coalescer.flush();
        }).doesNotThrowAnyException();

        assertThat(attempts).containsExactly("first", "first");
        assertThat(coalescer.trackedKeys()).isZero();
    }

    private void offer(String key, String userId) {
        offer(coalescer, key, userId);
    }

    private static void offer(AuthEventCoalescer to, String key, String userId) {
        to.offer(key, UserActivityRecord.builder().type(UserActivityType.API_KEY_USED)
                .action("api_key.authenticated").userId(userId).build());
    }

    /** Часы, которые переводит тест: окно считается по ним. */
    private static final class SettableClock extends Clock {
        private Instant now = Instant.parse("2026-12-22T03:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        Instant at(Duration offset) {
            return Instant.parse("2026-12-22T03:00:00Z").plus(offset);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
