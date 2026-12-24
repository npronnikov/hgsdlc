package ru.hgd.sdlc.adapters.externalgate.jenkins;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.model.RequestParameter;
import ru.hgd.sdlc.application.externalgate.model.RequestParameterException;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRequestParameters;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Референсный провайдер Jenkins. Пользователь не описывает протокол: правила
 * «зелёный build = SUCCESS, любой иной terminal = REWORK», разбор Location из
 * триггера, queue→build поллинг и формат callback закодированы здесь.
 */
@Component
public class JenkinsExternalGateProvider extends ru.hgd.sdlc.adapters.externalgate.BaseExternalGateAdapter {

    public static final String TYPE = "jenkins";
    public static final int MAX_FAILED_TESTS = 20;
    public static final int MAX_TEST_FAILURE_DETAIL_BYTES = 4096;
    private static final Pattern ITEM_NUMBER = Pattern.compile("[1-9][0-9]{0,18}");

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public String displayName() {
        return "Jenkins";
    }

    @Override
    protected List<String> rootKeys() {
        return List.of("job", "request");
    }

    @Override
    protected ProviderConfig parseProviderConfig(RawConfig raw) {
        Map<String, Object> connection = raw.section("connection");
        Map<String, Object> job = raw.section("job");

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
                parameters.put(paramName, String.valueOf(value));
            });
        }

        if (raw.root().containsKey("request") && raw.root().get("request") == null) {
            throw new RequestParameterException("REQUEST_PARAMETER_INVALID", "request");
        }
        return new JenkinsGateConfig(baseUrl, username, crumb, jobPath, parameters,
                ExternalGateRequestParameters.parse(raw.root().get("request"), parameters));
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
            if (request.privateParameters().stream().anyMatch(p -> p.in() == RequestParameter.Location.HEADER
                    && p.name().equalsIgnoreCase(field))) {
                throw new RequestParameterException("REQUEST_PARAMETER_RESERVED", "header parameter " + field);
            }
            ExternalGateRequestParameters.validateValue("Jenkins-Crumb", RequestParameter.Location.HEADER, crumb);
            Map<String, String> headers = new LinkedHashMap<>(request.headers());
            headers.put(field, crumb);
            // Include a dynamically named crumb in redaction metadata as well.
            List<RequestParameter> privateParameters = new ArrayList<>(request.privateParameters());
            privateParameters.add(new RequestParameter(field, crumb, RequestParameter.Location.HEADER));
            return new ExternalGateHttpRequest(request.method(), request.url(), headers, request.body(), privateParameters);
        } catch (RequestParameterException ex) {
            throw ex;
        } catch (Exception ex) {
            return request;
        }
    }

    @Override
    public ExternalGateHttpRequest buildTriggerRequest(ProviderConfig config, String secretValue, TriggerContext context) {
        JenkinsGateConfig cfg = (JenkinsGateConfig) config;
        Map<String, String> params = new LinkedHashMap<>(cfg.userParameters());
        Map<String, String> headers = authHeaders(cfg, secretValue);
        headers.put("Content-Type", "application/x-www-form-urlencoded");

        StringBuilder query = new StringBuilder();
        for (RequestParameter parameter : context.requestParameters()) {
            ExternalGateRequestParameters.validateValue(parameter.name(), parameter.in(), parameter.value());
            switch (parameter.in()) {
                case BODY -> params.put(parameter.name(), parameter.value());
                case HEADER -> headers.put(parameter.name(), parameter.value());
                case QUERY -> {
                    if (!query.isEmpty()) query.append('&');
                    query.append(urlEncode(parameter.name())).append('=').append(urlEncode(parameter.value()));
                }
            }
        }
        StringBuilder body = new StringBuilder();
        params.forEach((key, value) -> {
            if (body.length() > 0) {
                body.append('&');
            }
            body.append(urlEncode(key)).append('=').append(urlEncode(value));
        });
        String url = cfg.jobUrl() + "/buildWithParameters" + (query.isEmpty() ? "" : "?" + query);
        if (!context.requestParameters().isEmpty()) {
            ExternalGateRequestParameters.validateRequestSize(url, body.toString(), context.requestParameters());
        }
        return new ExternalGateHttpRequest(
                "POST",
                url,
                headers,
                body.toString(), context.requestParameters());
    }

    @Override
    public TriggerOutcome parseTriggerResponse(ProviderConfig config, ExternalGateHttpResponse response) {
        int code = response.statusCode();
        if (code == 201 || code == 200) {
            String location = response.headers() == null ? null : response.headers().get("Location");
            // После перехода прямо на страницу очереди Jenkins может не повторять Location.
            if (code == 200 && location == null) location = response.redirectPath();
            if (location == null || location.isBlank()) {
                return TriggerOutcome.error("INVALID_RESPONSE", "Trigger accepted but Location header is missing");
            }
            String queue = queueUrl((JenkinsGateConfig) config, location);
            if (queue == null) {
                return TriggerOutcome.error("INVALID_RESPONSE", "Jenkins Location does not identify a queue item");
            }
            return new TriggerOutcome(true, queue + "/", null, null);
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
        boolean queue = "QUEUE".equals(state.phase());
        // Старые попытки могли сохранить исходный Location или одно число из executable.number.
        String locator = queue ? queueUrl(cfg, state.locator()) : buildUrl(cfg, state.locator());
        if (locator == null) {
            throw new ProtocolException("INVALID_RESPONSE", "Invalid Jenkins poll locator", false);
        }
        String url = locator + "/api/json" + (queue ? "" : "?tree=number,url,building,result");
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
            if (executable.isObject() && (executable.hasNonNull("number") || executable.hasNonNull("url"))) {
                return pendingBuild((JenkinsGateConfig) config, executable);
            }
            return new PollPending("QUEUE", null);
        }
        boolean building = node.path("building").asBoolean(false);
        String result = node.path("result").asText(null);
        if (building || result == null) {
            if (!node.hasNonNull("number") && !node.hasNonNull("url")) {
                return new PollPending("BUILD", null);
            }
            return pendingBuild((JenkinsGateConfig) config, node);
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
        if (state == null || !"BUILD".equals(state.phase())) {
            return Optional.empty();
        }
        String locator = buildUrl(cfg, state.locator());
        if (locator == null) {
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

    // За reverse proxy Jenkins может вернуть внутренний адрес или путь без внешнего
    // префикса. Из ответа берём только номер. Все запросы с Basic идут через baseUrl.
    private static String itemNumber(String locator, String resourcePath, String baseUrl) {
        if (locator == null || locator.isBlank()) return null;
        try {
            URI uri = URI.create(locator.trim());
            if (uri.isOpaque() || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || (uri.isAbsolute() && !"http".equalsIgnoreCase(uri.getScheme())
                        && !"https".equalsIgnoreCase(uri.getScheme()))
                    || ((uri.isAbsolute() || uri.getRawAuthority() != null) && uri.getHost() == null)) {
                return null;
            }
            var path = pathSegments(uri.getRawPath());
            var resource = pathSegments(resourcePath);
            int start = path.size() - resource.size() - 1;
            if (start < 0 || !path.subList(start, path.size() - 1).equals(resource)) return null;
            // Сегмент /job/ в префиксе допустим только внутри явно настроенного пути прокси.
            var prefix = path.subList(0, start);
            if (prefix.contains("job") && !prefix.equals(pathSegments(URI.create(trimTrailing(baseUrl)).getRawPath()))) {
                return null;
            }
            String number = path.getLast();
            return ITEM_NUMBER.matcher(number).matches() ? number : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    // Сначала разделяем путь, чтобы %2F оставался частью имени. В пути '+' обозначает сам плюс.
    private static List<String> pathSegments(String path) {
        if (path.startsWith("/")) path = path.substring(1);
        if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        return Arrays.stream(path.split("/", -1))
                .map(segment -> URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8))
                .toList();
    }

    private static String queueUrl(JenkinsGateConfig cfg, String locator) {
        String number = itemNumber(locator, "/queue/item", cfg.baseUrl());
        return number == null ? null : trimTrailing(cfg.baseUrl()) + "/queue/item/" + number;
    }

    private static String buildUrl(JenkinsGateConfig cfg, String locator) {
        String number = locator != null && ITEM_NUMBER.matcher(locator).matches()
                ? locator : itemNumber(locator, cfg.jobUrlPath(), cfg.baseUrl());
        return number == null ? null : cfg.jobUrl() + "/" + number;
    }

    private static PollPending pendingBuild(JenkinsGateConfig cfg, JsonNode build) {
        String locator = buildUrl(cfg, build.path("number").asText(build.path("url").asText(null)));
        if (locator == null) {
            throw new ProtocolException("INVALID_RESPONSE", "Invalid Jenkins build locator", false);
        }
        return new PollPending("BUILD", locator);
    }

    private static String trustedBuildUrl(JenkinsGateConfig cfg, TerminalResult terminal) {
        if (terminal.buildNumber() != null) return buildUrl(cfg, terminal.buildNumber().toString());
        String url = terminal.buildUrl();
        return url != null && sameOrigin(cfg.baseUrl(), url) ? buildUrl(cfg, url) : null;
    }

    /**
     * Тот же origin, что и у базового URL: scheme и host равны (регистронезависимо),
     * порт равен с учётом дефолтов по схеме (443/80). Путь — свободный префикс,
     * любые пути под CI-хостом допустимы. Невалидный URL — не доверяем.
     */
    private static boolean sameOrigin(String baseUrl, String url) {
        try {
            URI base = URI.create(trimTrailing(baseUrl));
            URI candidate = base.resolve(url);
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
}
