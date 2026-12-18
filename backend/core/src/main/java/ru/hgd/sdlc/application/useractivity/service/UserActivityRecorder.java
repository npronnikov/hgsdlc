package ru.hgd.sdlc.application.useractivity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.ActivityActor;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.domain.useractivity.JournalUnavailableException;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.List;
import java.util.Set;

/**
 * Единая точка записи в журнал действий. Маршрут записи задаёт {@link ActivityWriteRoute}:
 * доказательные события пишутся синхронно, изменения — после коммита, просмотры — как получится.
 * Куда именно уходят события, решает адаптер за портом {@link UserActivityEventSink}: в таблицу
 * базы или в топик Kafka.
 * <p>
 * Аудит не должен уметь уронить бизнес-операцию: исключение уходит вызывающему только
 * у маршрута {@code SAME_TRANSACTION}, где журнал и операция коммитятся вместе. Это возможно,
 * лишь когда хранилище разделяет транзакцию операции; иначе (транспорт Kafka) доказательное
 * событие уходит после коммита, как изменение.
 */
@Service
public class UserActivityRecorder {

    private static final Logger log = LoggerFactory.getLogger(UserActivityRecorder.class);

    private final UserActivitySettingsCache settings;
    private final ActivityDetailsSanitizer sanitizer;
    private final ActivityRequestContextPort requestContext;
    private final UserActivityEventSink sink;
    private final UserActivityWriter writer;
    private final ClockPort clock;
    private final UserRepository users;
    private final String sourceNode;

    public UserActivityRecorder(UserActivitySettingsCache settings,
                                ActivityDetailsSanitizer sanitizer,
                                ActivityRequestContextPort requestContext,
                                UserActivityEventSink sink,
                                UserActivityWriter writer,
                                ClockPort clock,
                                UserRepository users,
                                AuditUserActivityProperties properties) {
        this.settings = settings;
        this.sanitizer = sanitizer;
        this.requestContext = requestContext;
        this.sink = sink;
        this.writer = writer;
        this.clock = clock;
        this.users = users;
        this.sourceNode = properties.getSourceNode();
    }

    /** Записывает действие маршрутом своего типа. */
    public void record(UserActivityRecord record) {
        dispatch(record, null);
    }

    /**
     * Записывает действие, уже завершённое HTTP-ответом (перехватчик), либо чтение, ответ на которое
     * не зависит от журнала (сводка и выгрузка журнала): после ответа, через очередь — транзакция
     * запроса к этому моменту закончилась.
     */
    public void recordAfterRequest(UserActivityRecord record) {
        dispatch(record, ActivityWriteRoute.AFTER_COMMIT);
    }

    /**
     * Записывает событие, которое обязано пережить откат бизнес-операции:
     * неудачный вход. Пишется синхронно в отдельной транзакции.
     */
    public void recordIndependent(UserActivityRecord record) {
        dispatch(record, ActivityWriteRoute.NEW_TRANSACTION);
    }

    private void dispatch(UserActivityRecord record, ActivityWriteRoute override) {
        try {
            if (!isJournalSelfEvent(record) && !settings.isEnabled(record.getType().category())) {
                return;
            }
            record = withRequestActor(record);
            ActivityRequestContext context = record.getContext() != null
                    ? record.getContext()
                    : requestContext.current().orElse(null);
            UserActivityEventEntity event =
                    UserActivityEventFactory.create(record, context, sanitizer, clock.now(), sourceNode);
            ActivityWriteRoute route = override != null ? override : ActivityWriteRoute.route(record.getType());
            switch (route) {
                case SAME_TRANSACTION -> appendJoined(event);
                case NEW_TRANSACTION -> writer.appendNow(event);
                case AFTER_COMMIT -> afterCommitOrNow(event);
                case BEST_EFFORT -> writer.enqueue(event);
            }
        } catch (RuntimeException ex) {
            boolean joinsBusinessTransaction = override == null
                    && ActivityWriteRoute.route(record.getType()) == ActivityWriteRoute.SAME_TRANSACTION
                    && sink.joinsTransaction();
            if (joinsBusinessTransaction) {
                // Журнал и бизнес-операция коммитятся вместе: без записи нет и операции. Клиент получает
                // понятный отказ с общим текстом, причина — одной строкой в журнал приложения.
                log.warn("user_activity_journal_unavailable type={} action={}", record.getType(), record.getAction(), ex);
                throw new JournalUnavailableException(ex);
            }
            log.warn("user_activity_record_failed type={} action={}",
                    record.getType(), record.getAction(), ex);
        }
    }

    /**
     * Журнал о самом себе: кто его читал, выгружал, чистил и как переключал, и что проверка нашла
     * в нём изменённым. Такие события не отключаются настройкой категории — иначе журнал можно
     * выключить или вычистить без следа.
     */
    static boolean isJournalSelfEvent(UserActivityRecord record) {
        return switch (record.getType()) {
            case AUDIT_DELIVERY_FAILED, ADMIN_AUDIT_TOGGLED, JOURNAL_ACCESSED, JOURNAL_PURGED, JOURNAL_ARCHIVED,
                 JOURNAL_INTEGRITY_FAILED -> true;
            // недоступность самого хранилища журнал сообщает и при выключенной категории «system»
            case COMPONENT_UNAVAILABLE -> "journal_store".equals(record.getEntityType());
            // категория export есть и у других выгрузок; здесь — только выгрузка самого журнала
            case EXPORT -> "user_activity".equals(record.getEntityType());
            default -> false;
        };
    }

    /** Доказательное событие: в транзакции операции, если хранилище её разделяет, иначе после коммита. */
    private void appendJoined(UserActivityEventEntity event) {
        if (sink.joinsTransaction() && !completionCallbacksAreRunning()) {
            sink.appendInCallerTransaction(List.of(UserActivityEventMapper.toContract(event)));
        } else {
            afterCommitOrNow(event);
        }
    }

    /** Актёр не задан точкой захвата — берём его из текущего запроса. */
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
        // запрос по API-ключу и поток планировщика не знают имени пользователя — снимок
        // отображаемого имени берём по логину, как у событий из браузера
        if (displayName == null && userId != null) {
            displayName = displayNameOf(userId);
        }
        if (userId == null && displayName == null) {
            return record;
        }
        return record.toBuilder().userId(userId).displayName(displayName).build();
    }

    private String displayNameOf(String userId) {
        try {
            return users.findByUsername(userId).map(User::getDisplayName).orElse(null);
        } catch (RuntimeException lookupFailure) {
            log.warn("user_activity_display_name_lookup_failed user={}", userId, lookupFailure);
            return null;
        }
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

    private void afterCommitOrNow(UserActivityEventEntity event) {
        if (!TransactionSynchronizationManager.isSynchronizationActive() || completionCallbacksAreRunning()) {
            writer.enqueue(event);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                writer.enqueue(event);
            }
        });
    }
}
