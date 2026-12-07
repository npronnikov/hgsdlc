package ru.hgd.sdlc.application.execution.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Ретрай-продолжение AI-ноды в той же сессии агента. Когда попытка падает с кодом из
 * {@code error-codes}, агент получает в сессии попытки короткий запрос с описанием ошибки
 * (что доработать), без отката workspace и без повторного запуска ноды с нуля.
 */
@Component
@ConfigurationProperties(prefix = "runtime.ai-retry-continuation")
public class AiRetryContinuationProperties {

    public static final String NODE_VALIDATION_FAILED = "NODE_VALIDATION_FAILED";
    public static final String NODE_SUMMARY_VALIDATION_FAILED = "NODE_SUMMARY_VALIDATION_FAILED";
    public static final String TRANSITION_NOT_FOUND = "TRANSITION_NOT_FOUND";
    public static final String ACP_TIMEOUT = "ACP_TIMEOUT";
    public static final String ACP_COMPLETION_OBSERVATION_LOST = "ACP_COMPLETION_OBSERVATION_LOST";

    /** Коды ошибок, которые лечатся продолжением в той же сессии. */
    private List<String> errorCodes = new ArrayList<>(List.of(
            NODE_VALIDATION_FAILED,
            NODE_SUMMARY_VALIDATION_FAILED,
            TRANSITION_NOT_FOUND,
            ACP_TIMEOUT,
            ACP_COMPLETION_OBSERVATION_LOST));

    /** Максимум продолжающих turn-ов на одну попытку ноды; {@code 0} выключает ретрай-продолжение. */
    private int maxAttempts = 2;

    public List<String> getErrorCodes() {
        return errorCodes;
    }

    public void setErrorCodes(List<String> errorCodes) {
        this.errorCodes = new ArrayList<>(errorCodes == null ? List.of() : errorCodes);
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = Math.max(0, maxAttempts);
    }

    public boolean isEnabled() {
        return maxAttempts > 0;
    }

    /** Нормализованные коды из настроек (uppercase, без пустых и дублей). */
    public Set<String> enabledErrorCodes() {
        Set<String> codes = new LinkedHashSet<>();
        for (String code : errorCodes == null ? List.<String>of() : errorCodes) {
            String normalized = TextUtil.trimToNull(code);
            if (normalized != null) {
                codes.add(normalized.toUpperCase(Locale.ROOT));
            }
        }
        return codes;
    }

    public boolean continuesOn(String errorCode) {
        return isEnabled() && errorCode != null && enabledErrorCodes().contains(errorCode.toUpperCase(Locale.ROOT));
    }
}
