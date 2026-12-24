package ru.hgd.sdlc.application.externalgate.service;

import ru.hgd.sdlc.application.externalgate.model.RequestParameter;
import ru.hgd.sdlc.application.externalgate.model.RequestParameterException;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Schema, collision and HTTP value checks shared by saving, launching and dispatch. */
public final class ExternalGateRequestParameters {
    public static final int MAX_URL_BYTES = 8 * 1024;
    private static final Set<String> MANAGED_HEADERS = Set.of("authorization", "proxy-authorization", "private-token", "host",
            "content-type", "content-length", "transfer-encoding", "connection", "cookie", "expect",
            "upgrade", "trailer", "te", "jenkins-crumb", "x-hgsdlc-callback-token");
    private static final ExternalGateParameterValueResolver VALUES = new ExternalGateParameterValueResolver();

    private ExternalGateRequestParameters() { }

    public static List<RequestParameter> parse(Object request, Map<String, String> legacy) {
        if (request == null) return List.of();
        if (!(request instanceof Map<?, ?> section) || section.size() != 1 || !section.containsKey("parameters")) {
            throw invalid("request must contain parameters");
        }
        if (!(section.get("parameters") instanceof List<?> rows)) throw invalid("request.parameters must be a list");
        if (rows.size() > 100) throw new RequestParameterException("REQUEST_PARAMETER_LIMIT_EXCEEDED", "request.parameters");
        List<RequestParameter> result = new ArrayList<>();
        Set<String> bodyQuery = new HashSet<>(legacy.keySet());
        Set<String> headers = new HashSet<>();
        for (int index = 0; index < rows.size(); index++) {
            if (!(rows.get(index) instanceof Map<?, ?> row) || !row.keySet().equals(Set.of("name", "value", "in"))
                    || !(row.get("name") instanceof String name) || !(row.get("value") instanceof String value)
                    || !(row.get("in") instanceof String placement)) throw invalid("request.parameters[" + index + "]");
            RequestParameter.Location location = switch (placement) {
                case "body" -> RequestParameter.Location.BODY;
                case "header" -> RequestParameter.Location.HEADER;
                case "query" -> RequestParameter.Location.QUERY;
                default -> throw invalid("request.parameters[" + index + "].in");
            };
            if (name.isBlank() || name.length() > 128 || name.codePoints().anyMatch(c -> Character.isWhitespace(c)
                    || Character.isISOControl(c)) || name.contains("${")) throw invalid("request.parameters[" + index + "].name");
            String lower = name.toLowerCase(Locale.ROOT);
            if (location == RequestParameter.Location.HEADER && MANAGED_HEADERS.contains(lower)) {
                throw new RequestParameterException("REQUEST_PARAMETER_RESERVED", placement + " parameter " + name);
            }
            if (location == RequestParameter.Location.HEADER && !name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) {
                throw invalid("request.parameters[" + index + "].name");
            }
            if (!(location == RequestParameter.Location.HEADER ? headers.add(lower) : bodyQuery.add(name))) {
                throw new RequestParameterException("REQUEST_PARAMETER_CONFLICT", placement + " parameter " + name);
            }
            try {
                VALUES.referencedEnvironment(value);
                if (!value.contains("${")) validateValue(name, location, value);
            } catch (RequestParameterException ex) { throw ex.at(placement + " parameter " + name); }
            result.add(new RequestParameter(name, value, location));
        }
        return List.copyOf(result);
    }

    public static void validateCompletion(
            ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ProviderConfig config,
            ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode mode) {
        if (mode == ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.CALLBACK
                && config.requestParameters().stream().noneMatch(parameter -> VALUES.isCallbackUrl(parameter.value()))) {
            throw new RequestParameterException("CALLBACK_PARAMETER_REQUIRED",
                    "request.parameters must include a parameter with value '${gate.callback_url}'");
        }
    }

    public static void validateValue(String name, RequestParameter.Location location, String value) {
        if (location == RequestParameter.Location.HEADER) {
            if (value.chars().anyMatch(c -> c < 32 || c > 126)) throw invalid("header parameter " + name);
            if (value.length() > 8 * 1024) throw new RequestParameterException("REQUEST_PARAMETER_LIMIT_EXCEEDED", "header parameter " + name);
        }
    }

    public static void validateRequestSize(String url, String body, List<RequestParameter> resolved) {
        int headers = resolved.stream().filter(p -> p.in() == RequestParameter.Location.HEADER)
                .mapToInt(p -> p.name().length() + p.value().length() + 4).sum();
        if (url.getBytes(StandardCharsets.UTF_8).length > MAX_URL_BYTES
                || body.getBytes(StandardCharsets.UTF_8).length > 256 * 1024 || headers > 16 * 1024) {
            throw new RequestParameterException("REQUEST_PARAMETER_LIMIT_EXCEEDED", "rendered request");
        }
    }

    private static RequestParameterException invalid(String field) {
        return new RequestParameterException("REQUEST_PARAMETER_INVALID", field);
    }
}
