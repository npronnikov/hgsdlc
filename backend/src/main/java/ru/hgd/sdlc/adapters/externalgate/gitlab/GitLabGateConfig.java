package ru.hgd.sdlc.adapters.externalgate.gitlab;

import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Разобранный YAML конфигурации gitlab-адаптера. Каноническая структура:
 * <pre>
 * connection: { baseUrl }
 * project: { id, ref, variables: {...} }
 * completion: { mode: polling|callback, timeout: 45m,
 *               polling: { interval: 10s } | callback: {} }
 * </pre>
 * Аутентификация — Personal/Project Access Token (секрет адаптера) в заголовке
 * PRIVATE-TOKEN. Callback-контекст передаётся только переменными пайплайна:
 * GitLab API не пробрасывает произвольные заголовки триггера в job.
 */
public record GitLabGateConfig(
        String baseUrl,
        String projectId,
        String ref,
        Map<String, String> variables,
        ExternalGateCompletionMode completionMode,
        Duration timeout,
        Duration pollInterval
) implements ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ProviderConfig {

    /** Ключ проекта допускается числом или путём namespace/project — путь
     *  кодируется в %2F для REST API v4. */
    public String encodedProjectId() {
        return projectId.replace("/", "%2F");
    }

    public String apiUrl() {
        return trimTrailingSlash(baseUrl) + "/api/v4/projects/" + encodedProjectId();
    }

    public String pipelineUrl(long pipelineId) {
        return apiUrl() + "/pipelines/" + pipelineId;
    }

    /** Отфильтрованные переменные: системные HGSDLC_* зарезервированы ядром. */
    public Map<String, String> userVariables() {
        Map<String, String> result = new LinkedHashMap<>();
        variables.forEach((key, value) -> {
            if (!key.startsWith("HGSDLC_")) {
                result.put(key, value);
            }
        });
        return result;
    }

    private static String trimTrailingSlash(String value) {
        String trimmed = value.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
