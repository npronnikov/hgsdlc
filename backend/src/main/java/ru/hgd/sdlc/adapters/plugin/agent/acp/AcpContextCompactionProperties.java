package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;

/**
 * Упреждающая компактизация контекста ACP-сессии: при заполнении окна модели
 * до порога (в процентах) платформа выполняет команду компактизации агента
 * отдельным turn-ом и продолжает задачу в той же сессии. Включается per-agent
 * записью в {@code commands}: агент без записи не компактизируется.
 */
@Component
@ConfigurationProperties(prefix = "runtime.acp.context-compaction")
public class AcpContextCompactionProperties {

    /** Команда компактизации по агентам (текст промпта turn-а). */
    private Map<String, String> commands;

    /**
     * Порог заполнения окна модели для запуска компактизации, %; запас нужен и
     * на крупный tool-результат одного шага агента, и на сам turn компактизации.
     */
    private int thresholdPercent = 80;

    /**
     * Окно модели по умолчанию (токены) — используется, только если каталог
     * моделей агента не отдаёт контекстное окно ({@code _meta.contextLimit}).
     */
    private long defaultContextWindowTokens = 262144;

    /** Максимум компактизаций на один turn ноды: защита от цикла, если компактизация не уменьшает контекст. */
    private int maxCompactionsPerTurn = 3;

    public String commandFor(String codingAgent) {
        if (codingAgent == null || commands == null) {
            return null;
        }
        String command = commands.get(codingAgent.trim().toLowerCase(Locale.ROOT).replace('-', '_'));
        if (command == null) {
            return null;
        }
        String trimmed = command.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public Map<String, String> getCommands() {
        return commands;
    }

    public void setCommands(Map<String, String> commands) {
        this.commands = commands;
    }

    public int getThresholdPercent() {
        return thresholdPercent;
    }

    public void setThresholdPercent(int thresholdPercent) {
        this.thresholdPercent = Math.min(100, Math.max(1, thresholdPercent));
    }

    public long getDefaultContextWindowTokens() {
        return defaultContextWindowTokens;
    }

    public void setDefaultContextWindowTokens(long defaultContextWindowTokens) {
        this.defaultContextWindowTokens = Math.max(1, defaultContextWindowTokens);
    }

    public int getMaxCompactionsPerTurn() {
        return maxCompactionsPerTurn;
    }

    public void setMaxCompactionsPerTurn(int maxCompactionsPerTurn) {
        this.maxCompactionsPerTurn = Math.max(1, maxCompactionsPerTurn);
    }
}
