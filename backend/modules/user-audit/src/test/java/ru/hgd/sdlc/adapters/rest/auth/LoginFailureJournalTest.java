package ru.hgd.sdlc.adapters.rest.auth;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import ru.hgd.sdlc.adapters.http.auth.AuthEventCoalescer;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Вход, отклонённый до службы входа: событие неудачной попытки и слияние повторов. */
class LoginFailureJournalTest {

    private static final String SHORTENED = "[unrecognized login, 1-4 chars]";

    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final ServletRequestContextAdapter contextAdapter = mock(ServletRequestContextAdapter.class);
    private final UserRepository users = mock(UserRepository.class);
    private final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");

    @Test
    void loginNamingAnAccountIsStoredWhole() {
        address("203.0.113.5");
        known("admin");

        journal(null).loginRejected(request, 400, "admin", "");

        UserActivityRecord event = independent();
        assertThat(event.getType()).isEqualTo(UserActivityType.LOGIN_FAILED);
        assertThat(event.getAction()).isEqualTo("auth.login");
        assertThat(event.getUserId()).isEqualTo("admin");
        assertThat(event.getNamesAccount()).isTrue();
        assertThat(event.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(event.getErrorCode()).isEqualTo("validation_error");
        assertThat(event.getErrorMessage()).isNull();
        assertThat(event.getDetails()).containsEntry("reason", "validation_failed")
                .containsEntry("attempted_username", "admin");
        assertThat(event.getContext().ip()).isEqualTo("203.0.113.5");
        assertThat(event.getContext().statusCode()).isEqualTo(400);
        verify(contextAdapter).of(request, 400);
    }

    // в поле логина по ошибке вводят пароль: текст без учётной записи хранится сокращённо — только диапазон длины
    @Test
    void loginWithoutAnAccountIsStoredShortened() {
        address("203.0.113.5");

        journal(null).loginRejected(request, 400, "bob", "");

        UserActivityRecord event = independent();
        assertThat(event.getUserId()).isEqualTo(SHORTENED);
        assertThat(event.getNamesAccount()).isFalse();
        assertThat(event.getDetails()).containsEntry("attempted_username", SHORTENED);
    }

    // учётную запись проверить нельзя: логин считается без учётной записи — сокращённый текст лучше возможного пароля
    @Test
    void failedAccountLookupIsStoredAsALoginWithoutAnAccount() {
        address("203.0.113.5");
        when(users.findByUsername("admin")).thenThrow(new IllegalStateException("store is down"));

        journal(null).loginRejected(request, 400, "admin", "");

        assertThat(independent().getUserId()).isEqualTo("[unrecognized login, 5-8 chars]");
    }

    // пароль события не касается: в событии его нет, заполненное поле лишь меняет вид сокращённого логина
    @Test
    void passwordIsNeverWrittenToTheEvent() {
        address("203.0.113.5");

        journal(null).loginRejected(request, 400, "bob", "hunter2-secret");

        UserActivityRecord event = independent();
        assertThat(event.getUserId()).isEqualTo("b•••• (3)");
        assertThat(event.toString()).doesNotContain("hunter2");
    }

    // неразбираемое тело или пустой логин: логина в событии нет вовсе, учётные записи журнал не читает
    @Test
    void rejectedRequestWithoutALoginCarriesNoLogin() {
        address("203.0.113.5");

        journal(null).loginRejected(request, 400, null, null);

        UserActivityRecord event = independent();
        assertThat(event.getUserId()).isEmpty();
        assertThat(event.getDetails()).containsEntry("attempted_username", "");
        assertThat(event.getErrorMessage()).isNull();
        verifyNoInteractions(users);
    }

    // тело не прошло проверку — поток таких запросов с одного адреса сливается в окно с числом повторов
    @Test
    void repeatsFromOneAddressAreMergedAndWrittenWhenTheWindowCloses() {
        address("203.0.113.5");
        AuthEventCoalescer coalescer = new AuthEventCoalescer(60, recorder::record);
        LoginFailureJournal journal = journal(coalescer);

        journal.loginRejected(request, 400, "bob", "");
        journal.loginRejected(request, 400, "bob", "");
        verify(recorder, times(1)).record(any());

        coalescer.flush();

        List<UserActivityRecord> events = recorded(2);
        assertThat(events).extracting(UserActivityRecord::getCoalesceCount).containsExactly(1, 1);
        assertThat(events.get(1).getDetails()).containsEntry("repeats", true)
                .containsEntry("reason", "validation_failed");
        verify(recorder, never()).recordIndependent(any());
    }

    // окно одно на адрес и на введённый логин: другой адрес или другой логин открывает своё
    @Test
    void anotherAddressOrAnotherLoginOpensItsOwnWindow() {
        when(contextAdapter.of(any(), eq(400))).thenReturn(context("203.0.113.5"), context("203.0.113.6"));
        LoginFailureJournal journal = journal(new AuthEventCoalescer(60, recorder::record));

        journal.loginRejected(request, 400, "bob", "");
        journal.loginRejected(request, 400, "bob", "");
        journal.loginRejected(request, 400, "carol", "");

        List<UserActivityRecord> events = recorded(3);
        assertThat(events).extracting(event -> event.getContext().ip())
                .containsExactly("203.0.113.5", "203.0.113.6", "203.0.113.6");
        assertThat(events).extracting(UserActivityRecord::getUserId)
                .containsExactly(SHORTENED, SHORTENED, "[unrecognized login, 5-8 chars]");
        assertThat(events).allSatisfy(event -> assertThat(event.getDetails()).doesNotContainKey("repeats"));
    }

    // слияние без писателя не сливает: событие уходит сразу и отдельно
    @Test
    void coalescerWithoutAJournalLeavesEachEventOnItsOwn() {
        address("203.0.113.5");

        journal(new AuthEventCoalescer(60)).loginRejected(request, 400, "bob", "");
        journal(new AuthEventCoalescer(60)).loginRejected(request, 400, "bob", "");

        assertThat(independent(2)).hasSize(2);
        verify(recorder, never()).record(any());
    }

    // без адаптера запроса событие уходит без адреса, агента и маршрута
    @Test
    void withoutAContextAdapterTheEventCarriesNoContext() {
        new LoginFailureJournal(recorder, null, null, users).loginRejected(request, 400, "admin", "");

        assertThat(independent().getContext()).isNull();
    }

    // без писателя журнал не ведётся: по этому признаку вызвавшая сторона не передаёт ему отказ
    @Test
    void withoutARecorderTheJournalIsDisabledAndWritesNothing() {
        LoginFailureJournal journal = new LoginFailureJournal(null, contextAdapter, null, users);

        assertThat(journal.isEnabled()).isFalse();
        journal.loginRejected(request, 400, "admin", "");

        verifyNoInteractions(recorder, contextAdapter, users);
    }

    @Test
    void journalWithARecorderIsEnabled() {
        assertThat(journal(null).isEnabled()).isTrue();
    }

    private LoginFailureJournal journal(AuthEventCoalescer coalescer) {
        return new LoginFailureJournal(recorder, contextAdapter, coalescer, users);
    }

    /** Введённый логин называет учётную запись. */
    private void known(String login) {
        when(users.findByUsername(login)).thenReturn(Optional.of(User.builder().id(UUID.randomUUID()).username(login)
                .enabled(true).createdAt(Instant.now()).build()));
    }

    private void address(String address) {
        when(contextAdapter.of(any(), eq(400))).thenReturn(context(address));
    }

    private static ActivityRequestContext context(String address) {
        return new ActivityRequestContext(address, "UA", "POST", "/api/auth/login", "r-1", 400);
    }

    private UserActivityRecord independent() {
        return independent(1).getFirst();
    }

    /** События, написанные в очередь писателя сразу, — минуя слияние повторов. */
    private List<UserActivityRecord> independent(int count) {
        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(count)).recordIndependent(captor.capture());
        return captor.getAllValues();
    }

    /** События, ушедшие рекордеру через слияние: событие, открывшее окно, и повторы закрывшихся окон. */
    private List<UserActivityRecord> recorded(int count) {
        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(count)).record(captor.capture());
        return captor.getAllValues();
    }
}
