package ru.hgd.sdlc.application.useractivity.service;

import java.util.UUID;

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
public interface ComponentAvailabilityTracker {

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

        /** Компонент принадлежит проекту: одно имя в двух проектах — два разных компонента. */
        public boolean projectScoped() {
            return projectScoped;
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

    /** Отказ класса недоступности: открывает серию одним событием или считает отказ в открытой серии. */
    void failed(ComponentKind kind, String component, UUID projectId, String errorCode, String errorMessage);

    /** Успех после серии отказов закрывает её событием {@code component.recovered}. */
    void succeeded(ComponentKind kind, String component, UUID projectId);
}
