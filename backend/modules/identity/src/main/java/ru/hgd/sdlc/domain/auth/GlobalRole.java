package ru.hgd.sdlc.domain.auth;

public enum GlobalRole {
    ADMIN("Администратор", "Administrator", "red", "admin"),
    FLOW_CONFIGURATOR("Конфигуратор флоу", "Flow configurator", "purple", "configurator"),
    // Видит только журнал действий пользователей — и больше ничего в платформе
    AUDITOR("Аудитор", "Auditor", "gold", "auditor");

    private final String ruLabel;
    private final String enLabel;
    private final String color;
    private final String category;

    GlobalRole(String ruLabel, String enLabel, String color, String category) {
        this.ruLabel = ruLabel;
        this.enLabel = enLabel;
        this.color = color;
        this.category = category;
    }

    public String label(boolean russian) { return russian ? ruLabel : enLabel; }
    public String color() { return color; }
    public String category() { return category; }
}
