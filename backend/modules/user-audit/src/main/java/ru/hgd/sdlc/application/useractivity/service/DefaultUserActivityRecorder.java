package ru.hgd.sdlc.application.useractivity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.ActivityActor;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/** Событие журнала собирается из того, что принесла точка захвата и текущий запрос: учётные записи журнал не перечитывает. */
@Service
public class DefaultUserActivityRecorder implements UserActivityRecorder {

    private static final Logger log = LoggerFactory.getLogger(DefaultUserActivityRecorder.class);
    private final UserActivitySettingsCache settings;
    private final ActivityDetailsSanitizer sanitizer;
    private final ActivityRequestContextPort requestContext;
    private final UserActivityWriter writer;
    private final ClockPort clock;
    private final String sourceNode;
    /** Последнее известное включение категории: отказ чтения настроек не выключает журнал задним числом. */
    private final Map<ActivityCategory, Boolean> lastKnownEnabled = new ConcurrentHashMap<>();
    /** Идентификаторы событий, которые недавно ушли писателю: повтор в пределах срока жизни в очередь не ставится. */
    private final RecentEventIds recentIds;
    /** Метрики журнала: захват и потеря; без реестра метрик — без операции. */
    @Autowired(required = false)
    AuditMetrics metrics = new AuditMetrics();

    public DefaultUserActivityRecorder(UserActivitySettingsCache settings,
                                ActivityDetailsSanitizer sanitizer,
                                ActivityRequestContextPort requestContext,
                                UserActivityWriter writer,
                                ClockPort clock,
                                AuditUserActivityProperties properties) {
        this.settings = settings;
        this.sanitizer = sanitizer;
        this.requestContext = requestContext;
        this.writer = writer;
        this.clock = clock;
        this.sourceNode = properties.getSourceNode();
        this.recentIds = new RecentEventIds(clock);
    }

    /** Записывает действие после коммита текущей транзакции (без транзакции — сразу), через очередь. */
    public void record(UserActivityRecord record) {
        dispatch(record, null);
    }

    /**
     * Записывает действие, уже завершённое HTTP-ответом (перехватчик), либо чтение, ответ на которое
     * не зависит от журнала (сводка и выгрузка журнала): сразу в очередь — транзакция запроса к этому
     * моменту закончилась.
     */
    public void recordAfterRequest(UserActivityRecord record) {
        dispatch(record, ActivityWriteRoute.AFTER_COMMIT);
    }

    /**
     * Записывает событие, которое обязано пережить откат бизнес-операции: неудачный вход. В очередь
     * сразу, не дожидаясь коммита, — иначе откат отменил бы и событие.
     */
    public void recordIndependent(UserActivityRecord record) {
        dispatch(record, ActivityWriteRoute.IMMEDIATE);
    }

    /**
     * Собирает событие из записи: маскировка, актёр запроса, контекст, время и инстанс. Null — категория
     * выключена или сборка не удалась; неудача журнала не должна касаться бизнес-операции, но событие,
     * не дошедшее до очереди, сосчитано и названо — иначе потеря невидима.
     */
    private UserActivityEventEntity prepare(UserActivityRecord record) {
        try {
            if (!isJournalSelfEvent(record) && !enabled(record.getType().category())) {
                return null;
            }
            record = withRequestActor(record);
            ActivityRequestContext context = record.getContext() != null
                    ? record.getContext()
                    : requestContext.current().orElse(null);
            return UserActivityEventFactory.create(record, context, sanitizer, clock.now(), sourceNode);
        } catch (RuntimeException ex) {
            dropped(record, "event_assembly_failed", ex);
            return null;
        }
    }

    /**
     * Категория включена; значение — из кеша настроек журнала, не из базы на каждом событии.
     * Отказ чтения не выключает журнал: действует последнее известное значение.
     */
    private boolean enabled(ActivityCategory category) {
        boolean known;
        try {
            known = settings.isEnabled(category);
        } catch (RuntimeException unreadable) {
            Boolean last = lastKnownEnabled.get(category);
            log.warn("user_activity_settings_unreadable category={} enabled={} error={}", category,
                    last == null || last, unreadable.toString());
            return last == null || last;
        }
        lastKnownEnabled.put(category, known);
        return known;
    }

    private void dispatch(UserActivityRecord record, ActivityWriteRoute override) {
        // запись журнала о самом себе идёт всегда — кеш повторов её не касается
        boolean always = isJournalSelfEvent(record);
        boolean repeats = record.getId() != null && !always;
        if (repeats && recentIds.seen(record.getId())) {
            log.debug("user_activity_event_repeat_not_enqueued id={} type={} action={}",
                    record.getId(), record.getType(), record.getAction());
            return;
        }
        long started = System.nanoTime();
        UserActivityEventEntity event = prepare(record);
        if (event == null) {
            metrics.capture(System.nanoTime() - started);
            return;
        }
        ActivityWriteRoute route = override != null ? override : ActivityWriteRoute.route(record.getType());
        if (route == ActivityWriteRoute.IMMEDIATE) {
            deliver(event, repeats);
            metrics.capture(System.nanoTime() - started);
            return;
        }
        try {
            afterCommitOrNow(event, repeats);
            metrics.capture(System.nanoTime() - started);
        } catch (RuntimeException ex) {
            dropped(record, "event_not_scheduled", ex);
            metrics.capture(System.nanoTime() - started);
        }
    }

    /**
     * Журнал о самом себе: кто его читал, выгружал, чистил и как переключал. Такие события
     * не отключаются настройкой категории — иначе журнал можно выключить или вычистить без следа.
     */
    static boolean isJournalSelfEvent(UserActivityRecord record) {
        return switch (record.getType()) {
            case AUDIT_DELIVERY_FAILED, ADMIN_AUDIT_TOGGLED, JOURNAL_ACCESSED, JOURNAL_PURGED, JOURNAL_ARCHIVED -> true;
            // категория export есть и у других выгрузок; здесь — только выгрузка самого журнала
            case EXPORT -> "user_activity".equals(record.getEntityType());
            default -> false;
        };
    }

    /** Актёр не задан точкой захвата — берём его из текущего запроса; отображаемое имя — только оттуда же. */
    private UserActivityRecord withRequestActor(UserActivityRecord record) {
        if (record.getUserId() != null && record.getDisplayName() != null) {
            return record;
        }
        // запрос входа по паролю мог принести чужой действующий токен: вошедший по нему — не актёр попытки входа
        ActivityActor actor = UserActivityEventFactory.isPasswordLogin(record.getType(), record.getAction())
                ? null : requestContext.currentActor().orElse(null);
        String userId = record.getUserId() != null ? record.getUserId() : actor != null ? actor.userId() : null;
        String displayName = record.getDisplayName() != null ? record.getDisplayName()
                : actor != null ? actor.displayName() : null;
        if (userId == null && displayName == null) {
            return record;
        }
        return record.toBuilder().userId(userId).displayName(displayName).build();
    }

    /**
     * Синхронизация, зарегистрированная изнутри {@code afterCommit} или {@code afterCompletion}
     * другой синхронизации, уже не будет вызвана: обход списка к этому моменту закончен.
     * Такой вызов возможен только после коммита (например, отправка вебхука), поэтому
     * событие уходит в очередь сразу.
     */
    private static boolean completionCallbacksAreRunning() {
        Set<Class<?>> owners = Set.of(TransactionSynchronizationManager.class, TransactionSynchronizationUtils.class);
        return StackWalker.getInstance(Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE)).walk(frames -> frames
                .filter(frame -> owners.contains(frame.getDeclaringClass()))
                .map(StackWalker.StackFrame::getMethodName)
                .anyMatch(name -> name.equals("triggerAfterCommit") || name.equals("triggerAfterCompletion")));
    }

    private void afterCommitOrNow(UserActivityEventEntity event, boolean repeats) {
        if (!TransactionSynchronizationManager.isSynchronizationActive() || completionCallbacksAreRunning()) {
            deliver(event, repeats);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                // исключение здесь дошло бы до вызывающего уже после коммита: операция выполнена
                deliver(event, repeats);
            }
        });
    }

    /**
     * Ставит событие в очередь писателя — без ожидания записи и без обращения к хранилищу из нити
     * вызова. Идентификатор запоминается только у принятого события: отклонённое писателем не
     * записано, и повтор с тем же идентификатором должен пройти.
     */
    private void deliver(UserActivityEventEntity event, boolean repeats) {
        try {
            writer.enqueue(event);
            if (repeats) {
                recentIds.remember(event.getId());
            }
            metrics.captured(true);
        } catch (RuntimeException ex) {
            dropped(event, "writer_rejected", ex);
        }
    }

    /** Событие не дошло до очереди: сосчитано и названо — без имени актёра в журнале приложения. */
    private void dropped(UserActivityRecord record, String reason, RuntimeException failure) {
        metrics.captured(false);
        metrics.dropped(reason);
        log.warn("user_activity_event_dropped type={} action={} category={} actor={} entity_type={} entity_id={} reason={}",
                record.getType(), record.getAction(), categoryOf(record), actorOf(record), record.getEntityType(),
                record.getEntityId(), reason, failure);
        countDropped();
    }

    /** Категория события: видно, какая группа событий теряется — сама категория ничего личного не называет. */
    private static ActivityCategory categoryOf(UserActivityRecord record) {
        return record.getType() == null ? null : record.getType().category();
    }

    /** Назван ли актёр события: {@code named}, {@code anonymous} или {@code none} — без самого имени. */
    private static String actorOf(UserActivityRecord record) {
        String userId = record.getUserId();
        if (userId == null || userId.isBlank()) {
            return "none";
        }
        return UserActivityRecord.ANONYMOUS.equals(userId) ? "anonymous" : "named";
    }

    private void dropped(UserActivityEventEntity event, String reason, RuntimeException failure) {
        dropped(UserActivityRecord.builder()
                .type(event.getEventType()).action(event.getAction()).userId(event.getUserId())
                .entityType(event.getEntityType()).entityId(event.getEntityId()).build(), reason, failure);
    }

    private void countDropped() {
        try {
            writer.countDropped();
        } catch (RuntimeException counterFailure) {
            log.debug("user_activity_dropped_counter_failed", counterFailure);
        }
    }

    /**
     * Идентификаторы событий, которые недавно ушли писателю. Событие с заданным идентификатором журнал
     * предлагает не один раз: истечение сессии — каждым запросом с этим токеном и проверкой срока на каждом
     * узле, — а хранилище каждый повтор отбрасывает, и очередь писателя со строкой реестра в журнале
     * приложения доставались впустую. Теперь повтор в пределах срока жизни до очереди не доходит.
     * <p>
     * Кеш ограничен: сверх предела уходит самый старый идентификатор, даже если его срок не истёк, —
     * порядок тот же, что и срок: запись живёт ровно срок жизни от принятого писателем события, повтор
     * его не продлевает. Поэтому событие, потерянное писателем уже после приёма, записывается повторным
     * предложением по истечении срока. Кеш живёт в памяти процесса: после перезапуска он пуст, и первое
     * предложение всегда проходит — единственность строки держится на хранилище, кеш лишь экономит очередь.
     */
    static final class RecentEventIds {

        private final int capacity;
        private final Duration lifetime;
        private final ClockPort clock;
        /** Идентификатор → до какого момента помнится; записи стоят по времени запоминания: голова старее хвоста. */
        private final LinkedHashMap<UUID, Instant> remembered = new LinkedHashMap<>();

        RecentEventIds(ClockPort clock) {
            this(AuditJournalDefaults.Recorder.MAX_REMEMBERED_EVENT_IDS, AuditJournalDefaults.Recorder.EVENT_ID_LIFETIME, clock);
        }

        RecentEventIds(int capacity, Duration lifetime, ClockPort clock) {
            this.capacity = Math.max(1, capacity);
            this.lifetime = lifetime;
            this.clock = clock;
        }

        /** Событие с этим идентификатором недавно ушло писателю: повтор в очередь не ставится. */
        synchronized boolean seen(UUID id) {
            Instant until = remembered.get(id);
            if (until == null) {
                return false;
            }
            // время неизвестно или срок истёк: запись повтор больше не держит
            Instant now = clock.now();
            if (now != null && until.isAfter(now)) {
                return true;
            }
            remembered.remove(id);
            return false;
        }

        /** Писатель принял событие: идентификатор помнится срок жизни, если его не вытеснит предел. */
        synchronized void remember(UUID id) {
            Instant now = clock.now();
            if (now == null) {
                // время неизвестно: ничего не помним, повтор идёт писателю, как и шёл
                return;
            }
            makeRoom(now);
            // перезапоминание переносит запись в хвост: её место в очереди на вытеснение — по новому сроку
            remembered.remove(id);
            remembered.put(id, now.plus(lifetime));
        }

        /** Освобождает место под запись: уходят просроченные с головы, а если все ещё свежие — самый старый. */
        private void makeRoom(Instant now) {
            Iterator<Map.Entry<UUID, Instant>> order = remembered.entrySet().iterator();
            while (order.hasNext() && !order.next().getValue().isAfter(now)) {
                order.remove();
            }
            while (remembered.size() >= capacity) {
                Iterator<Map.Entry<UUID, Instant>> eldest = remembered.entrySet().iterator();
                eldest.next();
                eldest.remove();
            }
        }

        /** Сколько идентификаторов помнится сейчас. */
        synchronized int size() {
            return remembered.size();
        }
    }
}
