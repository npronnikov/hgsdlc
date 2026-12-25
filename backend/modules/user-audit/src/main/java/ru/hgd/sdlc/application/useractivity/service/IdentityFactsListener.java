package ru.hgd.sdlc.application.useractivity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import ru.hgd.sdlc.application.auth.event.LoginRejected;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;

import java.time.Instant;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Единственный факт модуля identity, который читает журнал: вход отклонён — с кодом причины.
 * Отказ входа переживает откат транзакции издателя: пишется после её конца, без неё — сразу.
 * Ошибка подписки не мешает бизнес-операции.
 * <p>
 * Повторы дешёвых отказов считаются окном и дописываются одним событием с их числом: первое событие окна
 * пишется сразу, повторы — по таймеру вскоре после закрытия окна, с новым отказом после окна и при остановке.
 * Ни один отказ не теряется и не ждёт внешнего вызова.
 */
@Service
public class IdentityFactsListener implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(IdentityFactsListener.class);

    /** Отказы без проверки пароля: поток таких входов с одного адреса сливается в окно. */
    private static final Set<String> CHEAP_REJECTIONS = Set.of("user_not_found", "password_not_set",
            "account_disabled", "reserved_username");
    static final int CHEAP_REJECTION_WINDOW_SECONDS = 10;
    /** Проверка закрывшихся окон: повторы дописываются через несколько секунд после окна. */
    static final int FLUSH_SECONDS = Math.max(1, CHEAP_REJECTION_WINDOW_SECONDS / 4);
    /** Остановка сразу после веб-сервера и раньше писателя: новых отказов уже нет, очередь писателя ещё принимает. */
    private static final int PHASE = SmartLifecycle.DEFAULT_PHASE - 3_072;

    private final UserActivityRecorder recorder;
    /** null — контекст запроса не собирается: событие уходит без адреса, повторы не сливаются. */
    private final ActivityRequestContextPort requestContext;
    /** Окна повторов дешёвых отказов входа: по адресу и причине. */
    private final RejectionWindows cheapRejections;
    private ScheduledExecutorService flusher;
    private volatile boolean running;

    /** Для сборки контекстом: контекст запроса в урезанном контексте может отсутствовать. */
    @Autowired
    public IdentityFactsListener(UserActivityRecorder recorder, ObjectProvider<ActivityRequestContextPort> requestContext) {
        this(recorder, requestContext.getIfAvailable());
    }

    /** Ручная сборка: null — зависимости в этом контексте нет. */
    public IdentityFactsListener(UserActivityRecorder recorder, ActivityRequestContextPort requestContext) {
        this(recorder, requestContext, Instant::now);
    }

    IdentityFactsListener(UserActivityRecorder recorder, ActivityRequestContextPort requestContext,
                          Supplier<Instant> clock) {
        this.recorder = recorder;
        this.requestContext = requestContext;
        this.cheapRejections = new RejectionWindows(CHEAP_REJECTION_WINDOW_SECONDS, clock);
    }

    @Override
    public void start() {
        if (flusher != null) {
            return;
        }
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "user-activity-login-rejections");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::flushQuietly, FLUSH_SECONDS, FLUSH_SECONDS, TimeUnit.SECONDS);
        flusher = executor;
        running = true;
    }

    @Override
    public void stop() {
        running = false;
        ScheduledExecutorService executor = flusher;
        flusher = null;
        if (executor != null) {
            executor.shutdownNow();
        }
        // не записанные повторы уходят в очередь писателя, пока тот ещё работает
        cheapRejections.flushAll(recorder::recordIndependent);
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return PHASE;
    }

    /** Шаг таймера — и он же в тестах: окно закрывается без нового отказа. */
    void flushQuietlyForTest() {
        flushQuietly();
    }

    private void flushQuietly() {
        try {
            flushLoginRejections();
        } catch (RuntimeException failure) {
            log.warn("user_activity_login_rejections_flush_failed error={}", failure.toString());
        }
    }

    /** Отказ входа пишется после конца транзакции издателя — коммита или отката; без неё — сразу. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMPLETION, fallbackExecution = true)
    public void on(LoginRejected fact) {
        guard(fact, () -> {
            String account = fact.accountLogin();
            // в поле логина по ошибке вводят пароль: текст без учётной записи хранится сокращённо
            String attempted = AttemptedLogin.journalForm(fact.typedLogin(), null, account);
            UserActivityRecord event = LoginActivity.failed(attempted, fact.reason());
            if (CHEAP_REJECTIONS.contains(fact.reason()) && requestContext != null) {
                String address = requestContext.current().map(context -> String.valueOf(context.ip())).orElse("");
                cheapRejections.offer(address + '|' + fact.reason() + '|' + attempted, address, event,
                        recorder::recordIndependent);
                return;
            }
            recorder.recordIndependent(event);
        });
    }

    /** Дописывает повторы дешёвых отказов входа в закрывшихся окнах (вызов по таймеру). */
    public void flushLoginRejections() {
        cheapRejections.flush(recorder::recordIndependent);
    }

    /** Забывает окна повторов дешёвых отказов входа (для тестов одного контекста). */
    public void forgetLoginRejections() {
        cheapRejections.discard();
    }

    /** Журнал не мешает операции, факт о которой не смог записать. */
    private static void guard(Object fact, Runnable writing) {
        try {
            writing.run();
        } catch (RuntimeException failure) {
            log.warn("user_activity_identity_fact_failed fact={}", fact.getClass().getSimpleName(), failure);
        }
    }
}
