package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.adapters.externalgate.jenkins.JenkinsExternalGateProvider;
import ru.hgd.sdlc.application.externalgate.model.RequestParameter;
import ru.hgd.sdlc.application.externalgate.model.RequestParameterException;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateParameterValueResolver;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRedactor;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRequestParameters;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.hgd.sdlc.application.externalgate.model.RequestParameter.Location.*;

class ExternalGateRequestParametersTest {
    private final ExternalGateParameterValueResolver resolver = new ExternalGateParameterValueResolver();
    private final JenkinsExternalGateProvider provider = new JenkinsExternalGateProvider();
    private final Map<String, Object> model = Map.of("run", Map.of("id", "run-123"), "env", Map.of(
            "NAME", "staging", "VERSION", "${run.id}", "JSON", "{\"x\":1}", "FLAG", true, "COUNT", 12345,
            "OPTIONS", List.of(Map.of("name", "привет")), "EMPTY", List.of(), "EMPTY_OBJECT", Map.of()));
    private static final String CONFIG = """
            connection:
              baseUrl: https://jenkins.example
              username: svc
            job:
              path: folder/job
              parameters:
                LEGACY: '${env.NAME}'
            """;

    @Test
    void rendersLiteralScalarAndCompositeWithoutRecursiveEvaluation() {
        assertThat(value("smoke")).isEqualTo("smoke");
        assertThat(value("${env.NAME}")).isEqualTo("staging");
        assertThat(value("build-${run.id}-${env.NAME}")).isEqualTo("build-run-123-staging");
        assertThat(value("${env.VERSION}")).isEqualTo("${run.id}");
        assertThat(value("${env.JSON}")).isEqualTo("{\"x\":1}");
        assertThat(value("${env.FLAG}")).isEqualTo("true");
        assertThat(value("x-${env.COUNT}-${env.FLAG}")).isEqualTo("x-12345-true");
        assertThat(value(" ")).isEqualTo(" ");
        assertThat(value("")).isEmpty();
    }

    @Test
    void preservesNativeCollectionsAndEscapesHeaderJson() {
        assertThat(value("${env.OPTIONS}")).isEqualTo("[{\"name\":\"привет\"}]");
        assertThat(value("${env.OPTIONS?first}")).isEqualTo("{\"name\":\"привет\"}");
        assertThat(value("${env.EMPTY}")).isEqualTo("[]");
        assertThat(value("${env.EMPTY_OBJECT}")).isEqualTo("{}");
        String header = resolver.resolve(new RequestParameter("X-Options", "${env.OPTIONS}", HEADER), model).value();
        assertThat(header.chars().allMatch(c -> c >= 32 && c < 127)).isTrue();
        assertThat(header).contains("\\u");
        assertThatThrownBy(() -> value("options=${env.OPTIONS}"))
                .isInstanceOf(RequestParameterException.class).hasMessageContaining("PARAMETER_VALUE_TYPE_INVALID");
    }

    @Test
    void supportsFallbackAndReportsMissingValuesWithoutSourceData() {
        assertThat(value("${env.MISSING!\"default\"}")).isEqualTo("default");
        assertThat(value("${env.MISSING!\"}\"}")).isEqualTo("}");
        assertThatThrownBy(() -> value("secret-prefix-${env.MISSING}"))
                .hasMessageContaining("TEMPLATE_VAR_UNRESOLVED").hasMessageNotContaining("secret-prefix");
    }

    @Test
    void findsOnlyActualEnvironmentReferencesIncludingBracketSyntax() {
        assertThat(resolver.referencedEnvironment("${env.NAME}-${env[\"DEPLOY-NAME\"]!\"ok\"}"))
                .containsExactlyInAnyOrder("NAME", "DEPLOY-NAME");
        assertThat(resolver.referencedEnvironment("env.FAKE")).isEmpty();
        assertThat(resolver.referencedEnvironment("${\"env.FAKE\"}")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"<#assign x=1>${x}", "<#list 1..3 as x>${x}</#list>", "${.now}",
            "${env?api}", "${env.NAME?eval}", "${env.NAME?interpret}", "${1..10}",
            "${\"${.now}\"}", "${\"java.lang.System\"?new()}"})
    void rejectsNondeterministicOrExecutableExpressions(String text) {
        assertThatThrownBy(() -> resolver.referencedEnvironment(text))
                .isInstanceOf(RequestParameterException.class).hasMessageContaining("TEMPLATE_SYNTAX_ERROR");
    }

    @Test
    void supportsReadOnlyCollectionOperations() {
        assertThat(value("${env.OPTIONS?filter(x -> x.name == \"привет\")?first}"))
                .isEqualTo("{\"name\":\"привет\"}");
        assertThat(value("${env.OPTIONS?map(x -> x.name)?join(\",\")}")).isEqualTo("привет");
    }

    @Test
    void parsesNewSchemaAndPreservesLegacyLiteral() {
        var config = provider.parseAndValidate(CONFIG + """
                request:
                  parameters:
                    - name: CUSTOM
                      value: '${env.NAME}'
                      in: body
                """);
        var request = trigger(config, resolver.resolve(config.requestParameters(), model));
        assertThat(decode(request.body())).contains("LEGACY=${env.NAME}", "CUSTOM=staging");
        assertThat(config.requestParameters()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "{}", "{parameters: null}", "{parameters: 1}",
            "{parameters: [{name: X, value: 1, in: body}]}",
            "{parameters: [{name: X, value: x, in: path}]}",
            "{parameters: [{name: X, value: x, in: body, source: env}]}"})
    void rejectsInvalidRequestSchema(String request) {
        assertThatThrownBy(() -> provider.parseAndValidate(CONFIG + "request: " + request + "\n"))
                .isInstanceOf(RequestParameterException.class);
    }

    @Test
    void rejectsConflictsAndManagedFields() {
        assertThatThrownBy(() -> parse(row("LEGACY", "x", "query"))).hasMessageContaining("CONFLICT");
        assertThatThrownBy(() -> parse(row("same", "x", "body"), row("same", "y", "query")))
                .hasMessageContaining("CONFLICT");
        assertThatThrownBy(() -> parse(row("X-A", "x", "header"), row("x-a", "y", "header")))
                .hasMessageContaining("CONFLICT");
        for (String name : List.of("Private-Token", "Authorization", "Host", "Jenkins-Crumb")) {
            assertThatThrownBy(() -> parse(row(name, "x", "header"))).hasMessageContaining("RESERVED");
        }
        assertThat(parse(row("HGSDLC_RUN_ID", "${run.id}", "body"))).hasSize(1);
        assertThat(parse(row("X-A", "x", "header"), row("X-A", "y", "body"))).hasSize(2);
        assertThat(parse(row("Authorization", "job-input", "body"), row("Host", "job-input", "query"))).hasSize(2);
        assertThatThrownBy(() -> parse(row("X-A", "a\r\nX-B: evil", "header"))).hasMessageContaining("INVALID");
    }

    @Test
    void encodesAfterRenderingAndRedactsAllNewLocations() {
        String value = "a&b=c+% \"привет\"\n";
        var parameters = List.of(new RequestParameter("MY_BODY", value, BODY),
                new RequestParameter("MY_QUERY", value, QUERY), new RequestParameter("X-Custom", "private-header", HEADER));
        var request = trigger(provider.parseAndValidate(CONFIG), parameters);
        assertThat(decode(request.body())).contains("MY_BODY=" + value);
        assertThat(decode(URI.create(request.url()).getRawQuery())).isEqualTo("MY_QUERY=" + value);
        assertThat(request.headers()).containsEntry("X-Custom", "private-header")
                .containsEntry("Content-Type", "application/x-www-form-urlencoded");
        var redacted = ExternalGateRedactor.redactRequest(request);
        assertThat(redacted.body()).contains("MY_BODY=<redacted>").doesNotContain("a%26b");
        assertThat(redacted.url()).endsWith("MY_QUERY=<redacted>");
        assertThat(redacted.headers()).containsEntry("X-Custom", "<redacted>");
        assertThat(request.headers()).containsEntry("X-Custom", "private-header");
        assertThat(ExternalGateRedactor.safeUrl(request.url())).doesNotContain("a%26b");
    }

    @Test
    void dynamicCrumbCannotOverwriteCustomHeaderAndIsRedacted() {
        var config = provider.parseAndValidate(CONFIG);
        var response = new ExternalGateProviderPort.ExternalGateHttpResponse(200, Map.of(),
                "{\"crumbRequestField\":\"X-Dynamic\",\"crumb\":\"crumb-secret\"}");
        var collision = trigger(config, List.of(new RequestParameter("x-dynamic", "x", HEADER)));
        assertThatThrownBy(() -> provider.applyCrumb(config, collision, response)).hasMessageContaining("RESERVED");
        var request = provider.applyCrumb(config, trigger(config, List.of()), response);
        assertThat(ExternalGateRedactor.redactRequest(request).headers()).containsEntry("X-Dynamic", "<redacted>");
    }

    @Test
    void rejectsRequestLimitsWithoutTruncating() {
        var config = provider.parseAndValidate(CONFIG);
        assertThatThrownBy(() -> trigger(config, List.of(new RequestParameter("large", "x".repeat(9000), QUERY))))
                .hasMessageContaining("LIMIT_EXCEEDED");
        assertThatThrownBy(() -> trigger(config, List.of(new RequestParameter("large", "x".repeat(270000), BODY))))
                .hasMessageContaining("LIMIT_EXCEEDED");
    }

    private String value(String text) { return resolver.resolve(new RequestParameter("CUSTOM", text, BODY), model).value(); }
    private static Map<String, String> row(String name, String value, String in) { return Map.of("name", name, "value", value, "in", in); }
    @SafeVarargs private static List<RequestParameter> parse(Map<String, String>... rows) {
        return ExternalGateRequestParameters.parse(Map.of("parameters", List.of(rows)), Map.of("LEGACY", "literal"));
    }
    private ExternalGateProviderPort.ExternalGateHttpRequest trigger(ExternalGateProviderPort.ProviderConfig config,
                                                                    List<RequestParameter> parameters) {
        return provider.buildTriggerRequest(config, "token", new ExternalGateProviderPort.TriggerContext(
                UUID.randomUUID(), ExternalGateCompletionMode.POLLING, null,
                new ExternalGateProviderPort.RunContextParams(UUID.randomUUID(), "run/123", Map.of()), parameters));
    }
    private static String decode(String value) { return URLDecoder.decode(value, StandardCharsets.UTF_8); }
}
