package ru.hgd.sdlc.application.useractivity.service;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Доступность компонентов платформы — по исходам вызовов, которые журнал видит и так: запись
 * в хранилище, вызов агента, обращение к провайдеру SCM, адаптеру внешнего гейта и цели вебхука.
 * Отказ класса недоступности (транспорт, таймаут, соединение, хранилище) открывает серию одним
 * событием {@code component.unavailable}; пока серия открыта, дальнейшие отказы только считаются.
 * Первый успех после серии закрывает её событием {@code component.recovered}. Ответ, который
 * компонент дал (отклонение, ошибка данных), — доступность, а не отказ.
 * <p>
 * Серия держится в памяти узла: после перезапуска компонент считается доступным, и ещё
 * продолжающийся отказ открывает новую серию.
 */
@Service
public class ComponentAvailabilityTracker implements UserActivityWriter.StoreListener {

    private static final Logger log = LoggerFactory.getLogger(ComponentAvailabilityTracker.class);
    private static final String SYSTEM_ACTOR = "system";

    /** Компоненты, доступность которых отслеживается. */
    public enum ComponentKind {
        JOURNAL_STORE("journal_store", false),
        CODING_AGENT("coding_agent", false),
        SCM_PROVIDER("scm_provider", false),
        EXTERNAL_GATE_ADAPTER("external_gate_adapter", false),
        /** Цель вебхука принадлежит проекту: одно имя в двух проектах — две разные цели. */
        WEBHOOK_TARGET("webhook_target", true);

        private final String key;
        private final boolean projectScoped;

        ComponentKind(String key, boolean projectScoped) {
            this.key = key;
            this.projectScoped = projectScoped;
        }

        public String key() {
            return key;
        }

        /** Компонент, который стоит за исходящим вызовом журнала; null — вызов не отслеживается. */
        public static ComponentKind ofIntegrationSystem(String system) {
            return switch (system) {
                case "webhook" -> WEBHOOK_TARGET;
                case "scm" -> SCM_PROVIDER;
                case "external_gate" -> EXTERNAL_GATE_ADAPTER;
                default -> null;
            };
        }
    }

    /** Серия отказов одного компонента: с первого отказа до ближайшего успеха. */
    private static final class Episode {
        private final Instant firstFailureAt;
        private int failures;
        private boolean open;

        private Episode(Instant firstFailureAt) {
            this.firstFailureAt = firstFailureAt;
        }
    }

    private final UserActivityRecorder recorder;
    private final UserActivityWriter writer;
    private final ClockPort clock;
    private final AuditUserActivityProperties properties;
    private final Map<String, Episode> episodes = new ConcurrentHashMap<>();

    public ComponentAvailabilityTracker(UserActivityRecorder recorder,
                                        UserActivityWriter writer,
                                        ClockPort clock,
                                        AuditUserActivityProperties properties) {
        this.recorder = recorder;
        this.writer = writer;
        this.clock = clock;
        this.properties = properties;
    }

    @PostConstruct
    void subscribe() {
        writer.addStoreListener(this);
    }

    /** Неуспешный вызов компонента класса недоступности. */
    public void failed(ComponentKind kind, String component, UUID projectId, String errorCode, String errorMessage) {
        transition(() -> failedNow(kind, component, projectId, errorCode, errorMessage));
    }

    /** Компонент ответил на вызов — успехом или отказом по делу. */
    public void succeeded(ComponentKind kind, String component, UUID projectId) {
        transition(() -> succeededNow(kind, component, projectId));
    }

    @Override
    public void storeFailed(RuntimeException cause) {
        String name = storeName();
        String message = cause.getMessage() == null || cause.getMessage().isBlank()
                ? cause.getClass().getSimpleName() : cause.getMessage();
        failed(ComponentKind.JOURNAL_STORE, name, null, "store_unavailable", message);
    }

    @Override
    public void storeRecovered() {
        String name = storeName();
        succeeded(ComponentKind.JOURNAL_STORE, name, null);
    }

    /**
     * Переход следует за событием журнала, которое его вызвало: внутри транзакции он происходит
     * после её коммита — откат не оставляет серии, которой в журнале нет.
     */
    private static void transition(Runnable change) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            change.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                change.run();
            }
        });
    }

    private void failedNow(ComponentKind kind, String component, UUID projectId, String errorCode,
                           String errorMessage) {
        String key = key(kind, component, projectId);
        synchronized (episodes) {
            Episode episode = episodes.computeIfAbsent(key, ignored -> new Episode(clock.now()));
            episode.failures++;
            // серия уже открыта или отказов пока меньше порога: событие одно на переход
            if (episode.open || episode.failures < properties.effectiveComponentFailureThreshold()) {
                return;
            }
            episode.open = true;
        }
        // текст ошибки уходит целиком: фабрика события сначала маскирует его и лишь затем усекает до колонки
        String message = errorMessage == null || errorMessage.isBlank() ? null : errorMessage.strip();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("component_kind", kind.key());
        details.put("component", component);
        if (projectId != null) {
            details.put("project_id", projectId.toString());
        }
        if (errorCode != null) {
            details.put("error_code", errorCode);
        }
        if (message != null) {
            details.put("error_message", message);
        }
        record(kind, component, projectId, "component.unavailable", ActivityResult.FAILURE,
                errorCode, message, details);
    }

    private void succeededNow(ComponentKind kind, String component, UUID projectId) {
        String key = key(kind, component, projectId);
        Episode episode;
        long unavailableSeconds;
        synchronized (episodes) {
            episode = episodes.remove(key);
            // доступен и без серии: успех сам по себе не записывается
            if (episode == null || !episode.open) {
                return;
            }
            unavailableSeconds = Math.max(0, Duration.between(episode.firstFailureAt, clock.now()).toSeconds());
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("component_kind", kind.key());
        details.put("component", component);
        if (projectId != null) {
            details.put("project_id", projectId.toString());
        }
        details.put("unavailable_seconds", unavailableSeconds);
        details.put("failed_calls", episode.failures);
        record(kind, component, projectId, "component.recovered", ActivityResult.SUCCESS, null, null, details);
    }

    private void record(ComponentKind kind, String component, UUID projectId, String action,
                        ActivityResult result, String errorCode, String errorMessage,
                        Map<String, Object> details) {
        try {
            recorder.record(UserActivityRecord.builder()
                    .type(UserActivityType.COMPONENT_UNAVAILABLE)
                    .action(action)
                    .userId(SYSTEM_ACTOR)
                    .displayName(SYSTEM_ACTOR)
                    .onBehalfOf(SYSTEM_ACTOR)
                    .entityType(kind.key())
                    .entityId(component)
                    .entityTitle(component)
                    .projectId(projectId)
                    .result(result)
                    .errorCode(errorCode)
                    .errorMessage(errorMessage)
                    .details(details)
                    .build());
        } catch (RuntimeException auditFailure) {
            log.warn("user_activity_component_event_failed kind={} component={}", kind.key(), component, auditFailure);
        }
    }

    private static String key(ComponentKind kind, String component, UUID projectId) {
        // проект в ключе — только у компонента, который принадлежит проекту
        String scope = kind.projectScoped && projectId != null ? projectId.toString() : "";
        return kind.key() + '\u0000' + scope + '\u0000' + component;
    }

    private String storeName() {
        return properties.getSink().name().toLowerCase(Locale.ROOT);
    }
}
