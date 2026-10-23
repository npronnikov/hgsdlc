package ru.hgd.sdlc.adapters.externalgate.jenkins;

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
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Референсный провайдер Jenkins. Пользователь не описывает протокол: правила
 * «зелёный build = SUCCESS, любой иной terminal = REWORK», разбор Location из
 * триггера, queue→build поллинг и формат callback закодированы здесь.
 */
@Component
public class JenkinsExternalGateProvider implements ExternalGateProviderPort {

    public static final String TYPE = "jenkins";
    public static final int MAX_FAILED_TESTS = 20;
    public static final int MAX_TEST_FAILURE_DETAIL_BYTES = 4096;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public String type() {
        return TYPE;
    }

    private static final int CONFIG_YAML_MAX_CHARS = 16_000;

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
            org.yaml.snakeyaml.LoaderOptions loaderOptions = new org.yaml.snakeyaml.LoaderOptions();
            // Явные лимиты против YAML-бомб (дефолты snakeyaml меняться могут):
            // aliases и вложенность ограничены, даже если вендор ослабит дефолт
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
        // Схема строгая: посторонние корневые ключи — опечатка конфигурации,
        // молчаливо игнорировать нельзя (P2-замечание ревью)
        for (Map.Entry<?, ?> entry : root.entrySet()) {
            Object key = entry.getKey();
            if (key instanceof String rootKey
                    && !"connection".equals(rootKey)
                    && !"job".equals(rootKey)
                    && !"completion".equals(rootKey)) {
                throw new ValidationException("Unknown root key in adapter config: '" + rootKey
                        + "' (allowed: connection, job, completion)");
            }
        }
        Map<String, Object> connection = asMap(root.get("connection"), "connection");
        Map<String, Object> job = asMap(root.get("job"), "job");
        Map<String, Object> completion = asMap(root.get("completion"), "completion");

        String baseUrl = requireText(connection, "connection.baseUrl");
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            throw new ValidationException("connection.baseUrl must be an http(s) URL");
        }
        String username = requireText(connection, "connection.username");
        String jobPath = requireText(job, "job.path");
        if (jobPath.contains("..") || jobPath.contains("?")) {
            throw new ValidationException("job.path must be a plain folder/job path");
        }

        JenkinsGateConfig.CrumbMode crumb = JenkinsGateConfig.CrumbMode.AUTO;
        if (connection.containsKey("crumb")) {
            crumb = parseEnum(connection.get("crumb"), JenkinsGateConfig.CrumbMode.class, "connection.crumb");
        }

        Map<String, String> parameters = new LinkedHashMap<>();
        if (job.get("parameters") instanceof Map<?, ?> params) {
            params.forEach((key, value) -> {
                if (key == null || !(key instanceof String paramName)) {
                    throw new ValidationException("job.parameters keys must be strings");
                }
                if (paramName.startsWith("HGSDLC_")) {
                    throw new ValidationException("job.parameters must not use reserved HGSDLC_* names: " + paramName);
                }
                parameters.put(paramName, String.valueOf(value));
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
        JenkinsGateConfig.ContextPlacement placement = JenkinsGateConfig.ContextPlacement.BODY;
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
        } else {
            if (completion.get("callback") instanceof Map<?, ?> callback) {
                Object cp = callback.get("contextPlacement");
                if (cp != null) {
                    placement = parseEnum(cp, JenkinsGateConfig.ContextPlacement.class, "completion.callback.contextPlacement");
                }
            }
        }

        return new JenkinsGateConfig(baseUrl, username, crumb, jobPath, parameters,
                completionMode, timeout, pollInterval, placement);
    }

    @Override
    public ExternalGateHttpRequest buildTestConnectionRequest(ProviderConfig config, String secretValue) {
        JenkinsGateConfig cfg = (JenkinsGateConfig) config;
        return new ExternalGateHttpRequest(
                "GET",
                cfg.jobUrl() + "/api/json?tree=name,buildable,url",
                authHeaders(cfg, secretValue),
                null);
    }

    @Override
    public Optional<ExternalGateHttpRequest> buildCrumbRequest(ProviderConfig config, String secretValue) {
        JenkinsGateConfig cfg = (JenkinsGateConfig) config;
        if (cfg.crumb() == JenkinsGateConfig.CrumbMode.OFF) {
            return Optional.empty();
        }
        return Optional.of(new ExternalGateHttpRequest(
                "GET",
                trimTrailing(cfg.baseUrl()) + "/crumbIssuer/api/json",
                authHeaders(cfg, secretValue),
                null));
    }

    @Override
    public ExternalGateHttpRequest applyCrumb(
            ProviderConfig config,
            ExternalGateHttpRequest request,
            ExternalGateHttpResponse crumbResponse
    ) {
        if (crumbResponse == null || crumbResponse.statusCode() != 200 || crumbResponse.body() == null) {
            return request;
        }
        try {
            JsonNode node = objectMapper.readTree(crumbResponse.body());
            String crumb = node.path("crumb").asText(null);
            String field = node.path("crumbRequestField").asText("Jenkins-Crumb");
            if (crumb == null || crumb.isBlank()) {
                return request;
            }
            Map<String, String> headers = new LinkedHashMap<>(request.headers());
            headers.put(field, crumb);
            return new ExternalGateHttpRequest(request.method(), request.url(), headers, request.body());
        } catch (Exception ex) {
            return request;
        }
    }

    @Override
    public ExternalGateHttpRequest buildTriggerRequest(ProviderConfig config, String secretValue, TriggerContext context) {
        JenkinsGateConfig cfg = (JenkinsGateConfig) config;
        Map<String, String> params = new LinkedHashMap<>(cfg.userParameters());
        params.put("HGSDLC_RUN_ID", context.runParams().runId() == null
                ? "" : context.runParams().runId().toString());
        params.put("HGSDLC_RUN_BRANCH", nullToEmpty(context.runParams().workBranch()));
        context.runParams().repoBranchesByAlias().forEach((alias, branch) ->
                params.put("HGSDLC_REPO_" + alias.toUpperCase().replaceAll("[^A-Z0-9_]", "_") + "_BRANCH",
                        nullToEmpty(branch)));
        Map<String, String> headers = authHeaders(cfg, secretValue);
        headers.put("Content-Type", "application/x-www-form-urlencoded");

        if (cfg.completionMode() == ExternalGateCompletionMode.CALLBACK) {
            if (cfg.contextPlacement() == JenkinsGateConfig.ContextPlacement.HEADERS) {
                headers.put("X-HGSDLC-Gate-Id", context.gateId().toString());
                headers.put("X-HGSDLC-Callback-Url", nullToEmpty(context.callbackUrl()));
                headers.put("X-HGSDLC-Callback-Token", nullToEmpty(context.callbackToken()));
            } else {
                params.put("HGSDLC_GATE_ID", context.gateId().toString());
                params.put("HGSDLC_CALLBACK_URL", nullToEmpty(context.callbackUrl()));
                params.put("HGSDLC_CALLBACK_TOKEN", nullToEmpty(context.callbackToken()));
            }
        }
        StringBuilder body = new StringBuilder();
        params.forEach((key, value) -> {
            if (body.length() > 0) {
                body.append('&');
            }
            body.append(urlEncode(key)).append('=').append(urlEncode(value));
        });
        return new ExternalGateHttpRequest(
                "POST",
                cfg.jobUrl() + "/buildWithParameters",
                headers,
                body.toString());
    }

    @Override
    public TriggerOutcome parseTriggerResponse(ProviderConfig config, ExternalGateHttpResponse response) {
        int code = response.statusCode();
        if (code == 201 || code == 200) {
            String location = response.headers() == null ? null : response.headers().get("Location");
            if (location == null || location.isBlank()) {
                return TriggerOutcome.error("INVALID_RESPONSE", "Trigger accepted but Location header is missing");
            }
            return new TriggerOutcome(true, location, null, null);
        }
        if (code == 401 || code == 403) {
            return TriggerOutcome.error("AUTH_FAILURE", "Jenkins rejected credentials (HTTP " + code + ")");
        }
        if (code == 404) {
            return TriggerOutcome.error("JOB_NOT_FOUND", "Jenkins job not found: check job.path");
        }
        if (code >= 500) {
            return TriggerOutcome.error("PROVIDER_UNAVAILABLE", "Jenkins unavailable (HTTP " + code + ")");
        }
        return TriggerOutcome.error("INVALID_RESPONSE", "Unexpected trigger response HTTP " + code);
    }

    @Override
    public ExternalGateHttpRequest buildPollRequest(ProviderConfig config, ProviderExecutionState state, String secretValue) {
        JenkinsGateConfig cfg = (JenkinsGateConfig) config;
        String locator = trimTrailing(state.locator() == null ? cfg.jobUrl() : state.locator());
        String url;
        if ("QUEUE".equals(state.phase())) {
            url = locator + "/api/json";
        } else {
            url = locator + "/api/json?tree=number,url,building,result";
        }
        return new ExternalGateHttpRequest("GET", url, authHeaders(cfg, secretValue), null);
    }

    @Override
    public PollOutcome parsePollResponse(ProviderConfig config, ExternalGateHttpResponse response) {
        int code = response.statusCode();
        if (code == 401 || code == 403) {
            throw new ExternalGateProviderPort.ProtocolException("AUTH_FAILURE", "Jenkins rejected poll credentials (HTTP " + code + ")", false);
        }
        if (code == 404) {
            // Известная гонка Jenkins: queue item исчезает после старта build и GC-ится.
            throw new ExternalGateProviderPort.ProtocolException("LOCATOR_LOST",
                    "Jenkins queue/build item disappeared (HTTP 404)", false);
        }
        if (code >= 500) {
            throw new ExternalGateProviderPort.ProtocolException("PROVIDER_UNAVAILABLE", "Jenkins unavailable (HTTP " + code + ")", true);
        }
        if (code != 200) {
            throw new ExternalGateProviderPort.ProtocolException("INVALID_RESPONSE", "Unexpected poll response HTTP " + code, false);
        }
        JsonNode node = readTree(response.body());
        if ("QUEUE".equals(phaseOf(node, response))) {
            if (node.path("cancelled").asBoolean(false)) {
                return new PollTerminal(new TerminalResult(GateOutcome.REWORK, "QUEUED_CANCELLED", null, null));
            }
            JsonNode executable = node.path("executable");
            if (executable.isObject() && executable.has("number")) {
                return new PollPending("BUILD", executable.path("url").asText(executable.path("number").asText()));
            }
            return new PollPending("QUEUE", null);
        }
        boolean building = node.path("building").asBoolean(false);
        String result = node.path("result").asText(null);
        if (building || result == null) {
            return new PollPending("BUILD", node.path("url").asText(null));
        }
        return new PollTerminal(toTerminal(result,
                node.path("number").asInt(0) == 0 ? null : node.path("number").asInt(),
                node.path("url").asText(null)));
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
        Integer buildNumber = node.path("build_number").isNumber()
                ? node.path("build_number").asInt()
                : null;
        String buildUrl = node.path("build_url").asText(null);
        return new CallbackTerminal(toTerminal(result, buildNumber, buildUrl));
    }

    @Override
    public List<ExternalGateHttpRequest> buildEvidenceRequests(ProviderConfig config, TerminalResult terminal, String secretValue) {
        JenkinsGateConfig cfg = (JenkinsGateConfig) config;
        List<ExternalGateHttpRequest> requests = new ArrayList<>();
        if (terminal.outcome() != GateOutcome.REWORK) {
            return requests;
        }
        String buildUrl = trustedBuildUrl(cfg, terminal);
        if (buildUrl == null) {
            return requests;
        }
        // Порядок evidence: контрактный artifact (лучший доменный reason), затем
        // стандартный Test Report API, затем ограниченный console tail
        requests.add(new ExternalGateHttpRequest(
                "GET",
                trimTrailing(buildUrl) + "/artifact/hgsdlc-gate-result.json",
                authHeaders(cfg, secretValue),
                null));
        requests.add(new ExternalGateHttpRequest(
                "GET",
                trimTrailing(buildUrl) + "/testReport/api/json?tree=failCount,passCount,skipCount,"
                        + "suites[cases[className,name,status,errorDetails,errorStackTrace]]",
                authHeaders(cfg, secretValue),
                null));
        requests.add(new ExternalGateHttpRequest(
                "GET",
                trimTrailing(buildUrl) + "/logText/progressiveText?start=0",
                authHeaders(cfg, secretValue),
                null));
        return requests;
    }

    @Override
    public GateDecision buildDecision(
            ProviderConfig config,
            TerminalResult terminal,
            Map<String, ExternalGateHttpResponse> evidence
    ) {
        JenkinsGateConfig cfg = (JenkinsGateConfig) config;
        ObjectNode reason = objectMapper.createObjectNode();
        reason.put("jenkins_result", terminal.providerResult());
        if (terminal.buildNumber() != null) {
            reason.put("build_number", terminal.buildNumber());
        }
        String buildUrl = trustedBuildUrl(cfg, terminal);
        if (buildUrl != null) {
            reason.put("build_url", buildUrl);
            reason.put("report_url", buildUrl + "/testReport/");
        }
        if (terminal.outcome() == GateOutcome.SUCCESS) {
            return new GateDecision(GateOutcome.SUCCESS, "JENKINS_SUCCESS", "Jenkins build succeeded", reason);
        }
        // Контрактный artifact домен-специфичнее тест-репорта: если джоба положила
        // hgsdlc-gate-result.json, его code/message — приоритетный reason
        ExternalGateHttpResponse artifact = firstEvidence(evidence, "/artifact/hgsdlc-gate-result.json");
        if (artifact != null && artifact.statusCode() == 200 && artifact.body() != null
                && !artifact.body().isBlank()) {
            try {
                JsonNode contract = objectMapper.readTree(artifact.body());
                String code = contract.path("code").asText("");
                String message = contract.path("message").asText("");
                if (!code.isBlank()) {
                    reason.set("contract", contract);
                    return new GateDecision(GateOutcome.REWORK, code,
                            message.isBlank() ? "Jenkins gate artifact: " + code : message, reason);
                }
            } catch (Exception ignored) {
                // битый artifact — падаем на стандартные источники evidence
            }
        }
        ExternalGateHttpResponse testReport = firstEvidence(evidence, "/testReport/");
        if (testReport != null && testReport.statusCode() == 200) {
            JsonNode report = readTree(testReport.body());
            int failed = report.path("failCount").asInt(0);
            int passed = report.path("passCount").asInt(0);
            int skipped = report.path("skipCount").asInt(0);
            ObjectNode tests = reason.putObject("tests");
            tests.put("passed", passed);
            tests.put("failed", failed);
            tests.put("skipped", skipped);
            ArrayNode failures = tests.putArray("failures");
            int added = 0;
            boolean truncated = false;
            for (JsonNode suite : report.path("suites")) {
                for (JsonNode testCase : suite.path("cases")) {
                    String status = testCase.path("status").asText("");
                    if (!"FAILED".equalsIgnoreCase(status) && !"REGRESSION".equalsIgnoreCase(status)) {
                        continue;
                    }
                    if (added >= MAX_FAILED_TESTS) {
                        truncated = true;
                        break;
                    }
                    ObjectNode failure = failures.addObject();
                    failure.put("class_name", testCase.path("className").asText(""));
                    failure.put("test_name", testCase.path("name").asText(""));
                    failure.put("message", cap(testCase.path("errorDetails").asText(""), MAX_TEST_FAILURE_DETAIL_BYTES));
                    added++;
                }
            }
            tests.put("failures_truncated", truncated);
            if (failed > 0) {
                return new GateDecision(GateOutcome.REWORK, "JENKINS_TEST_FAILURE",
                        failed + " of " + (passed + failed + skipped) + " tests failed", reason);
            }
        }
        ExternalGateHttpResponse console = firstEvidence(evidence, "/logText/");
        if (console != null && console.statusCode() == 200 && console.body() != null) {
            String tail = tailLines(console.body(), 100);
            reason.put("console_excerpt", tail);
            reason.put("console_truncated", tail.length() < console.body().length());
        }
        String code = "QUEUED_CANCELLED".equals(terminal.providerResult())
                ? "JENKINS_BUILD_CANCELLED" : "JENKINS_BUILD_FAILED";
        String message = "Jenkins build completed with " + terminal.providerResult();
        return new GateDecision(GateOutcome.REWORK, code, message, reason);
    }

    @Override
    public Optional<ExternalGateHttpRequest> buildCancelRequest(
            ProviderConfig config,
            ProviderExecutionState state,
            String secretValue
    ) {
        JenkinsGateConfig cfg = (JenkinsGateConfig) config;
        if (state == null || state.locator() == null || state.locator().isBlank()) {
            return Optional.empty();
        }
        String locator = trimTrailing(state.locator());
        if (!locator.startsWith(cfg.jobUrl())) {
            return Optional.empty();
        }
        Map<String, String> headers = authHeaders(cfg, secretValue);
        headers.put("Content-Type", "application/x-www-form-urlencoded");
        return Optional.of(new ExternalGateHttpRequest("POST", locator + "/stop", headers, ""));
    }

    private TerminalResult toTerminal(String result, Integer buildNumber, String buildUrl) {
        if ("SUCCESS".equals(result)) {
            return new TerminalResult(GateOutcome.SUCCESS, result, buildNumber, buildUrl);
        }
        // FAILURE/UNSTABLE — осмысленные бизнес-исходы Jenkins (сломалась сборка /
        // упали тесты) → rework. ABORTED/NOT_BUILT и неизвестные строки — не
        // бизнес-вердикт: техническая ошибка гейта (failure-узел), а не rework.
        if ("FAILURE".equals(result) || "UNSTABLE".equals(result)) {
            return new TerminalResult(GateOutcome.REWORK, result, buildNumber, buildUrl);
        }
        throw new ExternalGateProviderPort.ProtocolException(
                "JENKINS_UNKNOWN_RESULT",
                "Jenkins build finished with unknown result '" + result + "'",
                false);
    }

    /**
     * URL билда из внешнего ответа (callback-тело / JSON опроса) валиден только
     * внутри сконфигурированного Jenkins: чужой хост иначе получил бы evidence-GET
     * с нашими Basic-кредами и ссылку в step-summary. Чужой URL отбрасываем и
     * строим свой от номера билда. Origin сверяем строго (scheme+host+port):
     * префиксная проверка пропускала https://ci.company.com.evil.io.
     */
    private static String trustedBuildUrl(JenkinsGateConfig cfg, TerminalResult terminal) {
        String url = terminal.buildUrl();
        if (url != null && !url.isBlank() && sameOrigin(cfg.baseUrl(), url)) {
            return trimTrailing(url);
        }
        if (terminal.buildNumber() == null) {
            return null;
        }
        return trimTrailing(cfg.jobUrl()) + "/" + terminal.buildNumber();
    }

    /**
     * Тот же origin, что и у базового URL: scheme и host равны (регистронезависимо),
     * порт равен с учётом дефолтов по схеме (443/80). Путь — свободный префикс,
     * любые пути под CI-хостом допустимы. Невалидный URL — не доверяем.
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

    private ExternalGateHttpResponse firstEvidence(Map<String, ExternalGateHttpResponse> evidence, String marker) {
        if (evidence == null) {
            return null;
        }
        // Ключи карты — URL запросов; ищем по маркеру типа evidence
        return evidence.entrySet().stream()
                .filter(entry -> entry.getKey() != null && entry.getKey().contains(marker))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
    }

    private Map<String, String> authHeaders(JenkinsGateConfig cfg, String secretValue) {
        Map<String, String> headers = new LinkedHashMap<>();
        String credentials = cfg.username() + ":" + nullToEmpty(secretValue);
        headers.put("Authorization", "Basic " + Base64.getEncoder()
                .encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
        return headers;
    }

    private JsonNode readTree(String body) {
        try {
            JsonNode node = objectMapper.readTree(body == null ? "" : body);
            if (node == null || !node.isObject()) {
                throw new ExternalGateProviderPort.ProtocolException("INVALID_RESPONSE", "Expected JSON object response", false);
            }
            return node;
        } catch (ExternalGateProviderPort.ProtocolException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ExternalGateProviderPort.ProtocolException("INVALID_RESPONSE", "Malformed JSON from Jenkins", false);
        }
    }

    private String phaseOf(JsonNode node, ExternalGateHttpResponse response) {
        if (node.has("executable") || node.has("why") || node.has("cancelled")) {
            return "QUEUE";
        }
        return "BUILD";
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

    private static String urlEncode(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8);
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

    private static <E extends Enum<E>> E parseEnum(Object raw, Class<E> type, String field) {
        String value;
        if (raw instanceof Boolean bool) {
            // YAML 1.1 читает голые on/off как boolean — нормализуем обратно
            value = bool ? "ON" : "OFF";
        } else {
            value = String.valueOf(raw).trim().toUpperCase();
        }
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException(field + " must be one of " + List.of(type.getEnumConstants()));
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
