package ru.hgd.sdlc.domain.auth;

public enum TeamRole {
    PRODUCT_OWNER("Владелец продукта", "Product owner", "green", "owner"),
    DEV("Разработчик", "Developer", "blue", "member"),
    QA("Тестировщик", "QA", "cyan", "member"),
    SA("Системный аналитик", "System analyst", "geekblue", "member"),
    TEAM_MEMBER("Участник команды", "Team member", "blue", "member");

    private final String ruLabel;
    private final String enLabel;
    private final String color;
    private final String category;

    TeamRole(String ruLabel, String enLabel, String color, String category) {
        this.ruLabel = ruLabel;
        this.enLabel = enLabel;
        this.color = color;
        this.category = category;
    }

    public String label(boolean russian) { return russian ? ruLabel : enLabel; }
    public String color() { return color; }
    public String category() { return category; }
}
