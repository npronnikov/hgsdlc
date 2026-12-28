package ru.hgd.sdlc.domain.useractivity;

/** Коды событий журнала действий: отдельная строка журнала и отдельный фильтр на странице. */
public enum UserActivityType {
    LOGIN(ActivityCategory.AUTH),
    LOGIN_FAILED(ActivityCategory.AUTH),
    LOGOUT(ActivityCategory.AUTH),
    /** Попытка обратиться к ресурсу без прав — на чтение так же, как на изменение. */
    ACCESS_DENIED(ActivityCategory.AUTH),

    USER_MUTATION(ActivityCategory.USER_MUTATION),

    ASSISTANT_REQUEST(ActivityCategory.ASSISTANT),
    ASSISTANT_DECIDED(ActivityCategory.ASSISTANT),

    USER_VIEW(ActivityCategory.USER_VIEW),

    ADMIN_SETTINGS_CHANGED(ActivityCategory.ADMIN),
    ADMIN_USER_CHANGED(ActivityCategory.ADMIN),
    ADMIN_AUDIT_TOGGLED(ActivityCategory.ADMIN),

    EXPORT(ActivityCategory.EXPORT),
    /** Кто открывал сам журнал, вычищал его и архивировал — действия с журналом протоколируются. */
    JOURNAL_ACCESSED(ActivityCategory.EXPORT),
    JOURNAL_PURGED(ActivityCategory.EXPORT),
    JOURNAL_ARCHIVED(ActivityCategory.EXPORT),

    API_KEY_USED(ActivityCategory.API_KEY_USED),

    /*
     * Системные события: платформа выполняет их без прямого действия человека. Подробность даёт действие,
     * исход — поле результата.
     */
    AUDIT_DELIVERY_FAILED(ActivityCategory.SYSTEM);

    private final ActivityCategory category;

    UserActivityType(ActivityCategory category) {
        this.category = category;
    }

    public ActivityCategory category() {
        return category;
    }
}
