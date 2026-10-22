package ru.hgd.sdlc.adapters.externalgate.jenkins;

import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Разобранный YAML конфигурации jenkins-адаптера. Каноническая структура:
 * <pre>
 * connection: { baseUrl, username, crumb: auto|on|off }
 * job: { path, parameters: {...} }
 * completion: { mode: polling|callback, timeout: 45m,
 *               polling: { interval: 10s } | callback: { contextPlacement: body } }
 * </pre>
 */
public record JenkinsGateConfig(
        String baseUrl,
        String username,
        CrumbMode crumb,
        String jobPath,
        Map<String, String> parameters,
        ExternalGateCompletionMode completionMode,
        Duration timeout,
        Duration pollInterval,
        ContextPlacement contextPlacement
) implements ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ProviderConfig {

    public enum CrumbMode { AUTO, ON, OFF }

    public enum ContextPlacement { BODY, HEADERS }

    public enum ContentType { FORM_URLENCODED }

    public Map<String, String> jobParameters() {
        return parameters == null ? Map.of() : parameters;
    }

    /** URL джобы с учётом вложенных папок: payments/preview-e2e → /job/payments/job/preview-e2e. */
    public String jobUrl() {
        String base = trimTrailingSlash(baseUrl);
        StringBuilder url = new StringBuilder(base);
        for (String segment : jobPath.split("/")) {
            if (!segment.isBlank()) {
                url.append("/job/").append(segment);
            }
        }
        return url.toString();
    }

    private static String trimTrailingSlash(String value) {
        String trimmed = value.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    /** Отфильтрованные параметры джобы: системные HGSDLC_* зарезервированы ядром. */
    public Map<String, String> userParameters() {
        Map<String, String> result = new LinkedHashMap<>();
        jobParameters().forEach((key, value) -> {
            if (!key.startsWith("HGSDLC_")) {
                result.put(key, value);
            }
        });
        return result;
    }
}
