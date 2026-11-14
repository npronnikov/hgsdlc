package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * Политика продолжения ACP-сессии вместо переделывания задачи узла: при ошибке
 * из retryable-error-codes (перечислены в application.yml) ран повторяет промпт
 * в ТОЙ ЖЕ сессии агента (session/load по сохранённому id), с экспоненциальным
 * backoff от initial до max.
 */
@Component
@ConfigurationProperties(prefix = "runtime.acp.session-resume")
public class AcpSessionResumeProperties {
    private boolean enabled = true;
    /** Коды AcpRuntimeException, при которых продолжаем сессию. */
    private List<String> retryableErrorCodes = List.of("ACP_REQUEST_FAILED", "ACP_TIMEOUT");
    /** Максимум попыток (включая первую). */
    private int maxAttempts = 10;
    private Duration initialBackoff = Duration.ofSeconds(3);
    private Duration maxBackoff = Duration.ofSeconds(30);

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public List<String> getRetryableErrorCodes() {
        return retryableErrorCodes == null ? List.of() : retryableErrorCodes;
    }

    public void setRetryableErrorCodes(List<String> retryableErrorCodes) {
        this.retryableErrorCodes = retryableErrorCodes;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public Duration getInitialBackoff() {
        return initialBackoff;
    }

    public void setInitialBackoff(Duration initialBackoff) {
        this.initialBackoff = initialBackoff;
    }

    public Duration getMaxBackoff() {
        return maxBackoff;
    }

    public void setMaxBackoff(Duration maxBackoff) {
        this.maxBackoff = maxBackoff;
    }

    /** 3s → 6s → 12s → 24s → 30s → 30s… (min(initial * 2^(attempt-1), max)). */
    public Duration backoffForAttempt(int attempt) {
        if (attempt < 1 || initialBackoff == null || initialBackoff.isZero() || initialBackoff.isNegative()) {
            return Duration.ZERO;
        }
        long multiplier = 1L << Math.min(attempt - 1, 62);
        try {
            Duration exponential = initialBackoff.multipliedBy(multiplier);
            return maxBackoff == null ? exponential : exponential.compareTo(maxBackoff) > 0 ? maxBackoff : exponential;
        } catch (ArithmeticException overflow) {
            return maxBackoff == null ? Duration.ofSeconds(Integer.MAX_VALUE) : maxBackoff;
        }
    }

    public boolean isRetryable(String errorCode) {
        return enabled && errorCode != null && !errorCode.startsWith("ACP_COMPLETION_")
                && getRetryableErrorCodes().contains(errorCode);
    }
}
