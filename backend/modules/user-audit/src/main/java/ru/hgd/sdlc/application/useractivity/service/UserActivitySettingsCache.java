package ru.hgd.sdlc.application.useractivity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;

import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Действующие настройки журнала — готовая копия целиком, и её читают из памяти: нить захвата события
 * к базе не обращается. Копию перечитывают одним запросом, и в один момент времени читает одна нить:
 * новая копия сменяет прежнюю разом.
 * <p>
 * Об изменении узнают из события после коммита ({@link UserActivitySettingsChangedEvent}), из уведомления
 * кластера и из периодической сверки с базей. Изменение, закоммиченное в этом экземпляре, действует уже
 * когда запрос вернулся: его нить сама дожидается чтения. Уведомление кластера базу не читает: нить
 * приёмника принимает ещё и уведомления Run и Assistant, поэтому она только будит фоновую нить.
 * <p>
 * До первой успешной загрузки действуют значения конфигурации; не удавшееся чтение повторяется с растущей
 * паузой. После успешной при отказе базы действует последняя прочитанная копия.
 * <p>
 * Сверка с базой раз в {@link AuditJournalDefaults.Settings#RECONCILE_MILLIS} ловит изменение, о котором
 * экземпляр не узнал: правку напрямую в базе или уведомление, пропущенное там, где кластерного канала нет.
 */
@Component
public class UserActivitySettingsCache implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(UserActivitySettingsCache.class);
    /** Запас фаз под веб-сервером, как у писателя: стартует раньше приёма запросов. */
    private static final int WEB_SERVER_PHASE_SPAN = 4_096;

    private final UserActivitySettingsResolver resolver;
    private final ScheduledExecutorService executor;
    /** Действующие настройки: одна готовая копия целиком — читатель видит либо прежнюю, либо новую. */
    private volatile Map<ActivityCategory, CategorySettings> snapshot;
    /** Одно чтение в момент времени: нить коммита и фоновая не читают базу одновременно. */
    private final ReentrantLock reading = new ReentrantLock();
    private final AtomicBoolean refreshScheduled = new AtomicBoolean();
    /** Изменение пришло, пока чтение шло или ждало: прочитанное могло устареть — читать снова. */
    private volatile boolean changed;
    /** Удалось ли прочитать базу хоть раз: до этого при отказе действуют значения конфигурации. */
    private volatile boolean loaded;
    private long retryMillis = AuditJournalDefaults.Settings.RETRY_MIN_MILLIS;
    private long reconcileMillis = AuditJournalDefaults.Settings.RECONCILE_MILLIS;
    private volatile boolean running;

    @Autowired
    public UserActivitySettingsCache(UserActivitySettingsResolver resolver) {
        this(resolver, Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "user-activity-settings");
            thread.setDaemon(true);
            return thread;
        }));
    }

    /** Ручная сборка (тесты): свой планировщик фонового чтения. */
    UserActivitySettingsCache(UserActivitySettingsResolver resolver, ScheduledExecutorService executor) {
        this.resolver = resolver;
        this.executor = executor;
        this.snapshot = resolver.configured();
    }

    public CategorySettings get(ActivityCategory category) {
        return snapshot.get(category);
    }

    public boolean isEnabled(ActivityCategory category) {
        return get(category).enabled();
    }

    public int retentionDays(ActivityCategory category) {
        return get(category).retentionDays();
    }

    /**
     * Действующие настройки всех категорий прямо из базы, одним запросом — мимо копии. Для работы
     * с необратимыми действиями: экземпляр мог не узнать об изменении, сделанном в другом.
     */
    public Map<ActivityCategory, CategorySettings> current() {
        return resolver.current();
    }

    /** Настройки изменились — в этом экземпляре или в другом: базу читает фоновая нить, нить вызова не читает. */
    public void requestRefresh() {
        changed = true;
        scheduleRefresh(0);
    }

    /** Изменение закоммичено: действует до возвращения из запроса, которое его сделало; откат события не даёт. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onSettingsChanged(UserActivitySettingsChangedEvent event) {
        refresh();
    }

    @Override
    public void start() {
        running = true;
        // до первого запроса — одна загрузка; не вышло — действуют значения конфигурации, повтор в фоне
        refresh();
        executor.scheduleWithFixedDelay(this::requestRefresh, reconcileMillis, reconcileMillis, TimeUnit.MILLISECONDS);
    }

    @Override
    public void stop() {
        running = false;
        executor.shutdownNow();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public int getPhase() {
        return SmartLifecycle.DEFAULT_PHASE - WEB_SERVER_PHASE_SPAN;
    }

    /** Читает базу, если изменение ещё не прочитано; чтение одно за раз. */
    private void refresh() {
        changed = true;
        reading.lock();
        try {
            if (changed) {
                load();
            }
        } finally {
            reading.unlock();
        }
    }

    private void refreshInBackground() {
        try {
            if (changed) {
                refresh();
            }
        } finally {
            refreshScheduled.set(false);
            if (changed || !loaded) {
                scheduleRefresh(retryMillis);
            }
        }
    }

    private void scheduleRefresh(long delayMillis) {
        if (!refreshScheduled.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.schedule(this::refreshInBackground, delayMillis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException stopped) {
            refreshScheduled.set(false);
        }
    }

    private void load() {
        changed = false;
        try {
            snapshot = resolver.current();
            loaded = true;
            retryMillis = AuditJournalDefaults.Settings.RETRY_MIN_MILLIS;
        } catch (RuntimeException unreadable) {
            // не прочитано — изменение всё ещё ждёт своего чтения
            changed = true;
            if (loaded) {
                log.warn("user_activity_settings_unreadable error={} hint=the last loaded settings stay in effect",
                        LogFailures.code(unreadable));
            } else {
                log.warn("user_activity_settings_unreadable error={} hint=configured settings stay in effect retry_millis={}",
                        LogFailures.code(unreadable), retryMillis);
                retryMillis = Math.min(retryMillis * 2, AuditJournalDefaults.Settings.RETRY_MAX_MILLIS);
                scheduleRefresh(retryMillis);
            }
        }
    }
}
