package ru.hgd.sdlc.adapters.externalgate.gitlab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Провайдер GitLab CI (Pipelines API v4) по образцу jenkins-провайдера:
 * триггер пайплайна с переменными → поллинг статуса → evidence (контрактный
 * артефакт job'а, затем trace) → решение. Callback-режим: контекст гейта
 * передаётся переменными пайплайна, job сам дёргает наш callback-URL тем же
 * контрактом {gate_id, building, result}, что и jenkins.
 */
@Component
public class GitLabExternalGateProvider implements ExternalGateProviderPort {

    public static final String TYPE = "gitlab";
    public static final int MAX_TRACE_EXCERPT_BYTES = 8192;
    /** Статусы GitLab, означающие «ещё работает» (created/waiting/preparing/pending/running/manual/scheduled). */
    private static final java.util.Set<String> RUNNING_STATUSES = java.util.Set.of(
            "created", "waiting", "waiting_for_resource", "preparing", "pending",
            "running", "manual", "scheduled");

    private static final int CONFIG_YAML_MAX_CHARS = 16_000;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public ProviderConfig parseAndValidate(String configYaml) {
        if (configYaml == null || configYaml.isBlank()) {
            throw new ValidationException("Adapter config YAML is empty");
        }
        if (configYaml.length() > CONFIG_YAML_MAX_CHARS) {
            throw new ValidationException("Adapter config YAML exceeds " + CONFIG_YAML_MAX_CHARS + " chars");
        }
        Object parsed;
        try {
            LoaderOptions loaderOptions = new LoaderOptions();
            // Явные лимиты против YAML-бомб — зеркально jenkins-провайдеру
            loaderOptions.setMaxAliasesForCollections(50);
            loaderOptions.setNestingDepthLimit(50);
            loaderOptions.setCodePointLimit(CONFIG_YAML_MAX_CHARS * 4);
            Yaml yaml = new Yaml(new SafeConstructor(loaderOptions));
            parsed = yaml.load(configYaml);
        } catch (Exception ex) {
            throw new ValidationException("Adapter config YAML is invalid: " + ex.getMessage());
        }
        if (!(parsed instanceof Map<?, ?> root)) {
            throw new ValidationException("Adapter config YAML must be a mapping");
        }
        // Схема строгая: посторонние корневые ключи — опечатка конфигурации
        for (Map.Entry<?, ?> entry : root.entrySet()) {
            Object key = entry.getKey();
            if (key instanceof String rootKey
                    && !"connection".equals(rootKey)
                    && !"project".equals(rootKey)
                    && !"completion".equals(rootKey)) {
                throw new ValidationException("Unknown root key in adapter config: '" + rootKey
                        + "' (allowed: connection, project, completion)");
            }
        }
        Map<String, Object> connection = asMap(root.get("connection"), "connection");
        Map<String, Object> project = asMap(root.get("project"), "project");
        Map<String, Object> completion = asMap(root.get("completion"), "completion");

        String baseUrl = requireText(connection, "connection.baseUrl");
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            throw new ValidationException("connection.baseUrl must be an http(s) URL");
        }
        String projectId = requireText(project, "project.id");
        if (projectId.contains("..") || projectId.contains("?") || projectId.contains(" ")) {
            throw new ValidationException("project.id must be a numeric id or namespace/project path");
        }
        String ref = requireText(project, "project.ref");
        if (ref.contains("..") || ref.contains("?") || ref.contains(" ")) {
            throw new ValidationException("project.ref must be a plain branch/tag name");
        }

        Map<String, String> variables = new LinkedHashMap<>();
        if (project.get("variables") instanceof Map<?, ?> vars) {
            vars.forEach((key, value) -> {
                if (key == null || !(key instanceof String varName)) {
                    throw new ValidationException("project.variables keys must be strings");
                }
                if (varName.startsWith("HGSDLC_")) {
                    throw new ValidationException("project.variables must not use reserved HGSDLC_* names: " + varName);
                }
                variables.put(varName, String.valueOf(value));
            });
        }

        String mode = requireText(completion, "completion.mode");
        ExternalGateCompletionMode completionMode;
        if ("polling".equals(mode)) {
            completionMode = ExternalGateCompletionMode.POLLING;
        } else if ("callback".equals(mode)) {
            completionMode = ExternalGateCompletionMode.CALLBACK;
        } else {
            throw new ValidationException("completion.mode must be polling or callback");
        }
        Duration timeout = parseDuration(requireText(completion, "completion.timeout"), "completion.timeout");
        if (timeout.isNegative() || timeout.isZero() || timeout.toMinutes() > 24 * 60) {
            throw new ValidationException("completion.timeout must be between 1m and 24h");
        }

        Duration pollInterval = Duration.ofSeconds(10);
        if (completionMode == ExternalGateCompletionMode.POLLING) {
            if (completion.get("polling") instanceof Map<?, ?> polling) {
                Object interval = polling.get("interval");
                if (interval != null) {
                    pollInterval = parseDuration(String.valueOf(interval), "completion.polling.interval");
                }
            }
            if (pollInterval.getSeconds() < 5 || pollInterval.getSeconds() > 600) {
                throw new ValidationException("completion.polling.interval must be between 5s and 10m");
            }
        }
        // callback-контекст у GitLab всегда переменными пайплайна (HEADERS невозможен):
        // completion.callback допускается как пустая секция-маркер

        return new GitLabGateConfig(baseUrl, projectId, ref, variables, completionMode, timeout, pollInterval);
    }

    @Override
    public ExternalGateHttpRequest buildTestConnectionRequest(ProviderConfig config, String secretValue) {
        GitLabGateConfig cfg = (GitLabGateConfig) config;
        return new ExternalGateHttpRequest("GET", cfg.apiUrl(), authHeaders(secretValue), null);
    }

    @Override
    public Optional<ExternalGateHttpRequest> buildCrumbRequest(ProviderConfig config, String secretValue) {
        // GitLab API не требует CSRF-crumb
        return Optional.empty();
    }

    @Override
    public ExternalGateHttpRequest applyCrumb(
            ProviderConfig config,
            ExternalGateHttpRequest request,
            ExternalGateHttpResponse crumbResponse
    ) {
        return request;
    }

    @Override
    public ExternalGateHttpRequest buildTriggerRequest(ProviderConfig config, String secretValue, TriggerContext context) {
        GitLabGateConfig cfg = (GitLabGateConfig) config;
        ObjectNode body = objectMapper.createObjectNode();
        body.put("ref", cfg.ref());
        // API создания пайплайна принимает variables МАССИВОМ {key, value}:
        // объектом GitLab молча игнорирует переменные
        ArrayNode variables = body.putArray("variables");
        addVariable(variables, "HGSDLC_RUN_ID", context.runParams().runId() == null
                ? "" : context.runParams().runId().toString());
        addVariable(variables, "HGSDLC_RUN_BRANCH", nullToEmpty(context.runParams().workBranch()));
        context.runParams().repoBranchesByAlias().forEach((alias, branch) ->
                addVariable(variables,
                        "HGSDLC_REPO_" + alias.toUpperCase().replaceAll("[^A-Z0-9_]", "_") + "_BRANCH",
                        nullToEmpty(branch)));
        if (cfg.completionMode() == ExternalGateCompletionMode.CALLBACK) {
            // Заголовки триггера GitLab не пробрасывает в job — только переменные
            addVariable(variables, "HGSDLC_GATE_ID", context.gateId().toString());
            addVariable(variables, "HGSDLC_CALLBACK_URL", nullToEmpty(context.callbackUrl()));
            addVariable(variables, "HGSDLC_CALLBACK_TOKEN", nullToEmpty(context.callbackToken()));
        }
        cfg.userVariables().forEach((key, value) -> addVariable(variables, key, value));
        Map<String, String> headers = authHeaders(secretValue);
        headers.put("Content-Type", "application/json");
        return new ExternalGateHttpRequest("POST", cfg.apiUrl() + "/pipeline", headers, body.toString());
    }

    @Override
    public TriggerOutcome parseTriggerResponse(ProviderConfig config, ExternalGateHttpResponse response) {
        GitLabGateConfig cfg = (GitLabGateConfig) config;
        int code = response.statusCode();
        if (code == 201 || code == 200) {
            JsonNode node = readTree(response.body());
            long pipelineId = node.path("id").asLong(0);
            if (pipelineId <= 0) {
                return TriggerOutcome.error("INVALID_RESPONSE", "Pipeline created but id is missing in response");
            }
            return new TriggerOutcome(true, cfg.pipelineUrl(pipelineId), null, null);
        }
        if (code == 401 || code == 403) {
            return TriggerOutcome.error("AUTH_FAILURE", "GitLab rejected token (HTTP " + code + ")");
        }
        if (code == 404) {
            return TriggerOutcome.error("PROJECT_NOT_FOUND", "GitLab project not found: check project.id");
        }
        if (code == 400) {
            return TriggerOutcome.error("INVALID_REQUEST", "GitLab rejected trigger: check project.ref (HTTP 400)");
        }
        if (code >= 500) {
            return TriggerOutcome.error("PROVIDER_UNAVAILABLE", "GitLab unavailable (HTTP " + code + ")");
        }
        return TriggerOutcome.error("INVALID_RESPONSE", "Unexpected trigger response HTTP " + code);
    }

    @Override
    public ExternalGateHttpRequest buildPollRequest(ProviderConfig config, ProviderExecutionState state, String secretValue) {
        GitLabGateConfig cfg = (GitLabGateConfig) config;
        // У GitLab нет очереди в терминах Jenkins: триггер сразу возвращает
        // пайплайн, locator всегда указывает на pipeline API URL
        String locator = trimTrailing(state.locator() == null || state.locator().isBlank()
                ? cfg.apiUrl() + "/pipelines"
                : state.locator());
        if (!locator.startsWith(cfg.apiUrl() + "/pipelines/")) {
            throw new ExternalGateProviderPort.ProtocolException("LOCATOR_LOST",
                    "Pipeline locator does not belong to configured project", false);
        }
        return new ExternalGateHttpRequest("GET", locator, authHeaders(secretValue), null);
    }

    @Override
    public PollOutcome parsePollResponse(ProviderConfig config, ExternalGateHttpResponse response) {
        int code = response.statusCode();
        if (code == 401 || code == 403) {
            throw new ExternalGateProviderPort.ProtocolException("AUTH_FAILURE",
                    "GitLab rejected poll token (HTTP " + code + ")", false);
        }
        if (code == 404) {
            throw new ExternalGateProviderPort.ProtocolException("LOCATOR_LOST",
                    "GitLab pipeline disappeared (HTTP 404)", false);
        }
        if (code >= 500) {
            throw new ExternalGateProviderPort.ProtocolException("PROVIDER_UNAVAILABLE",
                    "GitLab unavailable (HTTP " + code + ")", true);
        }
        if (code != 200) {
            throw new ExternalGateProviderPort.ProtocolException("INVALID_RESPONSE",
                    "Unexpected poll response HTTP " + code, false);
        }
        GitLabGateConfig cfg = (GitLabGateConfig) config;
        JsonNode node = readTree(response.body());
        String status = node.path("status").asText("");
        long pipelineId = node.path("id").asLong(0);
        String pipelineUrl = node.path("web_url").asText(null);
        if (status.isBlank()) {
            throw new ExternalGateProviderPort.ProtocolException("INVALID_RESPONSE",
                    "Pipeline response has no status field", false);
        }
        if (RUNNING_STATUSES.contains(status)) {
            // ещё работает: локатор — API URL пайплайна из собственного ответа
            // (web_url не годится для поллинга: это UI-ссылка)
            return new PollPending("PIPELINE",
                    pipelineId > 0 ? cfg.pipelineUrl(pipelineId) : null);
        }
        return new PollTerminal(toTerminal(status,
                pipelineId == 0 ? null : (int) pipelineId,
                pipelineUrl));
    }

    @Override
    public CallbackOutcome parseCallback(ProviderConfig config, String body, String eventId) {
        JsonNode node = readTree(body);
        if (node.path("building").asBoolean(false)) {
            return new CallbackIgnored("building=true: non-terminal event");
        }
        if (!node.has("result")) {
            throw new ValidationException("Callback payload has no result field");
        }
        String result = node.path("result").asText();
        Integer pipelineId = node.path("pipeline_id").isNumber()
                ? node.path("pipeline_id").asInt()
                : (node.path("build_number").isNumber() ? node.path("build_number").asInt() : null);
        String pipelineUrl = node.path("pipeline_url").asText(node.path("build_url").asText(null));
        return new CallbackTerminal(toTerminal(result, pipelineId, pipelineUrl));
    }

    @Override
    public List<ExternalGateHttpRequest> buildEvidenceRequests(ProviderConfig config, TerminalResult terminal, String secretValue) {
        GitLabGateConfig cfg = (GitLabGateConfig) config;
        List<ExternalGateHttpRequest> requests = new ArrayList<>();
        if (terminal.outcome() != GateOutcome.REWORK || terminal.buildNumber() == null) {
            return requests;
        }
        // Порядок evidence зеркален jenkins: контрактный artifact упавшего job'а
        // (доменный reason), затем trace (console). Job ищем по списку jobs пайплайна.
        requests.add(new ExternalGateHttpRequest(
                "GET", cfg.pipelineUrl(terminal.buildNumber()) + "/jobs", authHeaders(secretValue), null));
        return requests;
    }

    @Override
    public GateDecision buildDecision(
            ProviderConfig config,
            TerminalResult terminal,
            Map<String, ExternalGateHttpResponse> evidence
    ) {
        GitLabGateConfig cfg = (GitLabGateConfig) config;
        ObjectNode reason = objectMapper.createObjectNode();
        reason.put("gitlab_status", terminal.providerResult());
        if (terminal.buildNumber() != null) {
            reason.put("pipeline_id", terminal.buildNumber());
        }
        if (trustedWebUrl(cfg, terminal) != null) {
            reason.put("pipeline_url", trustedWebUrl(cfg, terminal));
        }
        if (terminal.outcome() == GateOutcome.SUCCESS) {
            return new GateDecision(GateOutcome.SUCCESS, "GITLAB_SUCCESS", "GitLab pipeline succeeded", reason);
        }
        // jobs-список пайплайна: первый упавший job — метаданные reason
        // (artifact/trace уже в evidence со второго прохода — по их URL, без job-метаданных)
        JsonNode failedJob = failedJobFromEvidence(evidence);
        java.util.function.BiFunction<String, Boolean, ExternalGateHttpResponse> pick = (marker, suffix) ->
                evidence == null ? null : evidence.entrySet().stream()
                        .filter(entry -> entry.getKey() != null && entry.getKey().contains(marker)
                                && (!suffix || entry.getKey().endsWith(marker)))
                        .map(Map.Entry::getValue)
                        .findFirst()
                        .orElse(null);
        ExternalGateHttpResponse artifact = pick.apply("/artifacts/hgsdlc-gate-result.json", true);
        ExternalGateHttpResponse trace = pick.apply("/trace", true);
        if (failedJob != null) {
            long jobId = failedJob.path("id").asLong(0);
            reason.put("failed_job_id", jobId);
            reason.put("failed_job_name", failedJob.path("name").asText(""));
            String webUrl = failedJob.path("web_url").asText(null);
            if (webUrl != null && sameOrigin(cfg.baseUrl(), webUrl)) {
                reason.put("failed_job_url", webUrl);
            }
            if (artifact != null && artifact.statusCode() == 200 && artifact.body() != null
                    && !artifact.body().isBlank()) {
                try {
                    JsonNode contract = objectMapper.readTree(artifact.body());
                    String code = contract.path("code").asText("");
                    String message = contract.path("message").asText("");
                    if (!code.isBlank()) {
                        reason.set("contract", contract);
                        return new GateDecision(GateOutcome.REWORK, code,
                                message.isBlank() ? "GitLab gate artifact: " + code : message, reason);
                    }
                } catch (Exception ignored) {
                    // битый artifact — падаем на trace
                }
            }
        }
        if (trace != null && trace.statusCode() == 200 && trace.body() != null) {
            String tail = tailLines(trace.body(), 100);
            reason.put("trace_excerpt", cap(tail, MAX_TRACE_EXCERPT_BYTES));
            reason.put("trace_truncated", tail.length() < trace.body().length());
        }
        return new GateDecision(GateOutcome.REWORK, "GITLAB_PIPELINE_FAILED",
                "GitLab pipeline finished with " + terminal.providerResult(), reason);
    }

    @Override
    public Optional<ExternalGateHttpRequest> buildCancelRequest(
            ProviderConfig config,
            ProviderExecutionState state,
            String secretValue
    ) {
        GitLabGateConfig cfg = (GitLabGateConfig) config;
        if (state == null || state.locator() == null || state.locator().isBlank()) {
            return Optional.empty();
        }
        String locator = trimTrailing(state.locator());
        if (!locator.startsWith(cfg.apiUrl() + "/pipelines/")) {
            return Optional.empty();
        }
        return Optional.of(new ExternalGateHttpRequest("POST", locator + "/cancel", authHeaders(secretValue), ""));
    }

    @Override
    public List<ExternalGateHttpRequest> buildFollowUpEvidenceRequests(
            ProviderConfig config,
            TerminalResult terminal,
            Map<String, ExternalGateHttpResponse> firstPassEvidence,
            String secretValue
    ) {
        GitLabGateConfig cfg = (GitLabGateConfig) config;
        JsonNode failedJob = failedJobFromEvidence(firstPassEvidence);
        if (failedJob == null) {
            return List.of();
        }
        long jobId = failedJob.path("id").asLong(0);
        if (jobId <= 0) {
            return List.of();
        }
        List<ExternalGateHttpRequest> requests = new ArrayList<>();
        requests.add(new ExternalGateHttpRequest(
                "GET", cfg.apiUrl() + "/jobs/" + jobId + "/artifacts/hgsdlc-gate-result.json",
                authHeaders(secretValue), null));
        requests.add(new ExternalGateHttpRequest(
                "GET", cfg.apiUrl() + "/jobs/" + jobId + "/trace",
                authHeaders(secretValue), null));
        return requests;
    }

    /** Первый упавший job из evidence-карты jobs-списка. */
    private JsonNode failedJobFromEvidence(Map<String, ExternalGateHttpResponse> evidence) {
        ExternalGateHttpResponse jobs = evidence == null ? null : evidence.entrySet().stream()
                .filter(entry -> entry.getKey() != null && entry.getKey().endsWith("/jobs"))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
        if (jobs == null || jobs.statusCode() != 200 || jobs.body() == null) {
            return null;
        }
        try {
            JsonNode list = objectMapper.readTree(jobs.body());
            if (!list.isArray()) {
                return null;
            }
            JsonNode firstFailed = null;
            for (JsonNode job : list) {
                if ("failed".equals(job.path("status").asText(""))) {
                    firstFailed = job;
                    break;
                }
                if (firstFailed == null && "success".equals(job.path("status").asText(""))) {
                    // если упавших нет, но пайплайн failed (например, allow_failure),
                    // возьмём последний job для trace
                    firstFailed = job;
                }
            }
            return firstFailed;
        } catch (Exception ex) {
            return null;
        }
    }

    private TerminalResult toTerminal(String result, Integer pipelineId, String pipelineUrl) {
        String normalized = result == null ? "" : result.trim().toLowerCase(java.util.Locale.ROOT);
        if ("success".equals(normalized)) {
            return new TerminalResult(GateOutcome.SUCCESS, normalized, pipelineId, pipelineUrl);
        }
        // failed — бизнес-исход (упали тесты/сборка) → rework. canceled/skipped
        // и неизвестные строки — не бизнес-вердикт: техническая ошибка гейта
        // (зеркало jenkins: FAILURE/UNSTABLE → rework, ABORTED/NOT_BUILT → technical)
        if ("failed".equals(normalized)) {
            return new TerminalResult(GateOutcome.REWORK, normalized, pipelineId, pipelineUrl);
        }
        if (RUNNING_STATUSES.contains(normalized)) {
            // терминальным такой статус быть не должен, но защита от гонок статусов
            throw new ExternalGateProviderPort.ProtocolException("INVALID_RESPONSE",
                    "Pipeline is still running: " + normalized, true);
        }
        throw new ExternalGateProviderPort.ProtocolException("GITLAB_UNKNOWN_RESULT",
                "GitLab pipeline finished with non-business result '" + result + "'", false);
    }

    /** web_url из ответа валиден только на сконфигурированном GitLab-инстансе. */
    private String trustedWebUrl(GitLabGateConfig cfg, TerminalResult terminal) {
        String url = terminal.buildUrl();
        if (url != null && !url.isBlank() && sameOrigin(cfg.baseUrl(), url)) {
            return trimTrailing(url);
        }
        return null;
    }

    /**
     * Тот же origin, что и у базового URL: scheme и host равны (регистронезависимо),
     * порт равен с учётом дефолтов по схеме (443/80). Путь — свободный префикс.
     * Невалидный URL — не доверяем. Строгая проверка вместо префиксной (defence
     * in depth): startsWith пропускал https://git.company.com.evil.io — URL пока
     * только отображается, но префиксная проверка — именно тот баг, что утечка
     * кредитов, стоило бы URL'у когда-нибудь пойти в запрос.
     */
    private static boolean sameOrigin(String baseUrl, String url) {
        try {
            URI base = URI.create(trimTrailing(baseUrl));
            URI candidate = URI.create(trimTrailing(url));
            String scheme = candidate.getScheme();
            String host = candidate.getHost();
            if (scheme == null || host == null
                    || !scheme.equalsIgnoreCase(base.getScheme())
                    || !host.equalsIgnoreCase(base.getHost())) {
                return false;
            }
            return effectivePort(candidate) == effectivePort(base);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /** Порт с подстановкой дефолта по схеме: https без порта ≡ :443, http ≡ :80. */
    private static int effectivePort(URI uri) {
        if (uri.getPort() >= 0) {
            return uri.getPort();
        }
        if ("https".equalsIgnoreCase(uri.getScheme())) {
            return 443;
        }
        if ("http".equalsIgnoreCase(uri.getScheme())) {
            return 80;
        }
        return -1;
    }

    private static void addVariable(ArrayNode variables, String key, String value) {
        ObjectNode entry = variables.addObject();
        entry.put("key", key);
        entry.put("value", value);
    }

    private Map<String, String> authHeaders(String secretValue) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("PRIVATE-TOKEN", nullToEmpty(secretValue));
        return headers;
    }

    private JsonNode readTree(String body) {
        try {
            JsonNode node = objectMapper.readTree(body == null ? "" : body);
            if (node == null) {
                throw new ExternalGateProviderPort.ProtocolException("INVALID_RESPONSE",
                        "Expected JSON response", false);
            }
            return node;
        } catch (ExternalGateProviderPort.ProtocolException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ExternalGateProviderPort.ProtocolException("INVALID_RESPONSE",
                    "Malformed JSON from GitLab", false);
        }
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String trimTrailing(String value) {
        String result = value == null ? "" : value;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private static String cap(String value, int maxBytes) {
        if (value == null) {
            return "";
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return value;
        }
        return new String(bytes, 0, maxBytes, StandardCharsets.UTF_8) + "…";
    }

    private static String tailLines(String value, int lines) {
        if (value == null) {
            return "";
        }
        String[] split = value.split("\n");
        if (split.length <= lines) {
            return value;
        }
        return String.join("\n", java.util.Arrays.copyOfRange(split, split.length - lines, split.length));
    }

    private static Duration parseDuration(String raw, String field) {
        String value = raw.trim().toLowerCase();
        try {
            long amount = Long.parseLong(value.replaceAll("[smh]", ""));
            if (value.endsWith("s")) {
                return Duration.ofSeconds(amount);
            }
            if (value.endsWith("m")) {
                return Duration.ofMinutes(amount);
            }
            if (value.endsWith("h")) {
                return Duration.ofHours(amount);
            }
            return Duration.ofSeconds(amount);
        } catch (Exception ex) {
            throw new ValidationException(field + " must look like 45m, 10s or 2h");
        }
    }

    private static Map<String, Object> asMap(Object raw, String field) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new ValidationException(field + " section is required and must be a mapping");
        }
        Map<String, Object> result = new TreeMap<>();
        map.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    private static String requireText(Map<String, Object> map, String field) {
        Object value = map.get(field.substring(field.indexOf('.') + 1));
        if (value == null || String.valueOf(value).isBlank()) {
            throw new ValidationException(field + " is required");
        }
        return String.valueOf(value).trim();
    }
}
