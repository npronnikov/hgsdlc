package ru.hgd.sdlc.domain.useractivity;

/** Коды событий журнала действий: отдельная строка журнала и отдельный фильтр на странице. */
public enum UserActivityType {
    LOGIN(ActivityCategory.AUTH),
    LOGIN_FAILED(ActivityCategory.AUTH),
    LOGOUT(ActivityCategory.AUTH),
    SESSION_EXPIRED(ActivityCategory.AUTH),
    /** Попытка обратиться к ресурсу без прав — на чтение так же, как на изменение. */
    ACCESS_DENIED(ActivityCategory.AUTH),

    USER_MUTATION(ActivityCategory.USER_MUTATION),

    SCHEDULER_MUTATION(ActivityCategory.SCHEDULER_MUTATION),

    ASSISTANT_REQUEST(ActivityCategory.ASSISTANT),
    ASSISTANT_DECIDED(ActivityCategory.ASSISTANT),

    USER_VIEW(ActivityCategory.USER_VIEW),

    SECRET_VIEW(ActivityCategory.SECRET_VIEW),

    ADMIN_SETTINGS_CHANGED(ActivityCategory.ADMIN),
    ADMIN_ROLE_CHANGED(ActivityCategory.ADMIN),
    ADMIN_USER_CHANGED(ActivityCategory.ADMIN),
    ADMIN_AUDIT_TOGGLED(ActivityCategory.ADMIN),

    EXPORT(ActivityCategory.EXPORT),
    /** Кто открывал сам журнал, вычищал его и архивировал — действия с журналом протоколируются. */
    JOURNAL_ACCESSED(ActivityCategory.EXPORT),
    JOURNAL_PURGED(ActivityCategory.EXPORT),
    JOURNAL_ARCHIVED(ActivityCategory.EXPORT),
    /** Плановая проверка нашла изменённую строку или разрыв цепочки журнала. */
    JOURNAL_INTEGRITY_FAILED(ActivityCategory.EXPORT),

    API_KEY_USED(ActivityCategory.API_KEY_USED),

    /*
     * Системные события. Платформа выполняет их без прямого действия человека: жизненный
     * цикл запуска, открытие гейта, вызов агента, публикация, исходящие вызовы. Подробность
     * даёт действие (run.started, publication.failed, …), исход — поле результата.
     */
    RUN_EVENT(ActivityCategory.SYSTEM),
    GATE_EVENT(ActivityCategory.SYSTEM),
    AGENT_EVENT(ActivityCategory.SYSTEM),
    PUBLICATION_EVENT(ActivityCategory.SYSTEM),
    INTEGRATION_CALL(ActivityCategory.SYSTEM),
    AUDIT_DELIVERY_FAILED(ActivityCategory.SYSTEM),
    /** Компонент платформы перестал отвечать ({@code component.unavailable}) и снова заработал ({@code component.recovered}). */
    COMPONENT_UNAVAILABLE(ActivityCategory.SYSTEM);

    private final ActivityCategory category;

    UserActivityType(ActivityCategory category) {
        this.category = category;
    }

    public ActivityCategory category() {
        return category;
    }
}
