package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.externalgate.gitlab.GitLabExternalGateProvider;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * GitLab-провайдер: схема конфига (строгие корневые ключи, зарезервированные
 * переменные), триггер с контекстом рана, терминальные/небизнес-статусы,
 * двухпроходный evidence (jobs → artifact/trace), cancel и redaction-контракт.
 */
class GitLabExternalGateProviderTest {

    private static final String VALID_YAML = """
            connection:
              baseUrl: https://gitlab.preview.internal
            project:
              id: my-group/payments
              ref: main
              variables:
                ENVIRONMENT: preview
            """;

    private final GitLabExternalGateProvider provider = new GitLabExternalGateProvider();

    @Test
    void parsesAndValidatesPollingConfig() {
        var config = provider.parseAndValidate(VALID_YAML);
        assertThat(config).isNotNull();
        assertThat(((ru.hgd.sdlc.adapters.externalgate.gitlab.GitLabGateConfig) config).apiUrl())
                .isEqualTo("https://gitlab.preview.internal/api/v4/projects/my-group%2Fpayments");
    }

    @Test
    void rejectsUnknownRootKeysAndReservedVariables() {
        String unknownRoot = VALID_YAML + "\njob:\n  path: x\n";
        assertThatThrownBy(() -> provider.parseAndValidate(unknownRoot))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("Unknown root key")
                .hasMessageContaining("job");

        String reserved = VALID_YAML.replace("ENVIRONMENT: preview", "HGSDLC_RUN_ID: hack");
        assertThat(((ru.hgd.sdlc.adapters.externalgate.gitlab.GitLabGateConfig) provider.parseAndValidate(reserved)).userVariables())
                .containsEntry("HGSDLC_RUN_ID", "hack");
    }

    @Test
    void triggerBuildsPipelineRequestWithRunContextAndCallbackVariables() throws Exception {
        var config = provider.parseAndValidate(VALID_YAML);
        UUID gateId = UUID.randomUUID();
        var request = provider.buildTriggerRequest(
                config,
                "glpat-secret",
                new ExternalGateProviderPort.TriggerContext(
                        gateId,
                        ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.CALLBACK,
                        "https://hgsdlc/api/external-gates/callback/gitlab",
                        new ExternalGateProviderPort.RunContextParams(
                                UUID.fromString("00000000-0000-0000-0000-000000000009"),
                                "run/abc",
                                Map.of("payments", "run/abc"))));

        assertThat(request.method()).isEqualTo("POST");
        // эндпоинт создания пайплайна — в единственном числе: /pipeline
        assertThat(request.url())
                .isEqualTo("https://gitlab.preview.internal/api/v4/projects/my-group%2Fpayments/pipeline");
        assertThat(request.headers().get("PRIVATE-TOKEN")).isEqualTo("glpat-secret");
        assertThat(request.headers().get("Content-Type")).isEqualTo("application/json");
        com.fasterxml.jackson.databind.JsonNode body = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(request.body());
        assertThat(body.path("ref").asText()).isEqualTo("main");
        assertThat(triggerVariable(body, "ENVIRONMENT")).isEqualTo("preview");
        assertThat(body.path("variables").size()).isEqualTo(1);
        assertThat(request.body()).doesNotContain("HGSDLC_");
        org.assertj.core.api.Assertions.assertThat(body.path("variables").toString()).doesNotContain("HGSDLC_CALLBACK_TOKEN");
        assertThat(request.headers()).doesNotContainKey("X-HGSDLC-Callback-Token");
    }

    @Test
    void explicitParametersCarryRepositoriesCallbackAndAllLocationsWithoutLeakingToJournal() throws Exception {
        String yaml = VALID_YAML + """
                request:
                  parameters:
                    - {name: REPOSITORIES, value: '${repositories}', in: body}
                    - {name: RETURN_URL, value: '${gate.callback_url}', in: body}
                    - {name: HGSDLC_RUN_ID, value: '${run.id}', in: body}
                    - {name: X-Input, value: '${env.HEADER}', in: header}
                    - {name: label, value: '${env.LABEL}', in: query}
                """;
        var config = provider.parseAndValidate(yaml);
        var resolver = new ru.hgd.sdlc.application.externalgate.service.ExternalGateParameterValueResolver();
        var resolved = resolver.resolve(config.requestParameters(), Map.of(
                "run", Map.of("id", "run-id"), "gate", Map.of("callback_url", "https://hg/callback/run/attempt"),
                "env", Map.of("HEADER", "private-header", "LABEL", "private & label"),
                "repositories", List.of(Map.of("repo_url", "ssh://git/backend.git", "work_branch", "custom/branch"))));
        var request = provider.buildTriggerRequest(config, "secret", new ExternalGateProviderPort.TriggerContext(
                null, ExternalGateCompletionMode.CALLBACK, null,
                new ExternalGateProviderPort.RunContextParams(null, null, Map.of()), resolved));
        var body = new com.fasterxml.jackson.databind.ObjectMapper().readTree(request.body());
        var repos = new com.fasterxml.jackson.databind.ObjectMapper().readTree(triggerVariable(body, "REPOSITORIES"));
        assertThat(repos.get(0).path("work_branch").asText()).isEqualTo("custom/branch");
        assertThat(triggerVariable(body, "RETURN_URL")).isEqualTo("https://hg/callback/run/attempt");
        assertThat(triggerVariable(body, "HGSDLC_RUN_ID")).isEqualTo("run-id");
        assertThat(request.body()).doesNotContain("HGSDLC_GATE_ID", "HGSDLC_RUN_BRANCH");
        assertThat(request.headers()).containsEntry("X-Input", "private-header");
        assertThat(request.url()).endsWith("?label=private+%26+label");
        var redacted = ru.hgd.sdlc.application.externalgate.service.ExternalGateRedactor.redactRequest(request);
        assertThat(redacted.body()).contains("<redacted>").doesNotContain("custom/branch", "https://hg/callback");
        assertThat(redacted.headers().get("X-Input")).isEqualTo("<redacted>");
        assertThat(redacted.url()).doesNotContain("private");
    }

    @Test
    void triggerResponseParsesPipelineIdIntoTrustedLocator() {
        var config = provider.parseAndValidate(VALID_YAML);
        var outcome = provider.parseTriggerResponse(config, response(201, """
                {"id": 487, "iid": 12, "status": "pending", "web_url": "https://gitlab.preview.internal/my-group/payments/-/pipelines/487"}
                """));
        assertThat(outcome.accepted()).isTrue();
        assertThat(outcome.queueUrl())
                .isEqualTo("https://gitlab.preview.internal/api/v4/projects/my-group%2Fpayments/pipelines/487");

        assertThat(provider.parseTriggerResponse(config, response(404, "{}")).errorCode())
                .isEqualTo("PROJECT_NOT_FOUND");
        assertThat(provider.parseTriggerResponse(config, response(401, "{}")).errorCode())
                .isEqualTo("AUTH_FAILURE");
    }

    @Test
    void pollMapsRunningAndBusinessStatuses() {
        var config = provider.parseAndValidate(VALID_YAML);
        String url = "https://gitlab.preview.internal/api/v4/projects/my-group%2Fpayments/pipelines/487";

        var running = provider.parsePollResponse(config, response(200,
                "{\"id\": 487, \"status\": \"running\"}"));
        assertThat(running).isInstanceOf(ExternalGateProviderPort.PollPending.class);
        assertThat(((ExternalGateProviderPort.PollPending) running).locator())
                .isEqualTo("https://gitlab.preview.internal/api/v4/projects/my-group%2Fpayments/pipelines/487");
        // маппинг терминальных статусов:
        var success = provider.parsePollResponse(config, response(200,
                "{\"id\": 487, \"status\": \"success\", \"web_url\": \"" + url + "\"}"));
        assertThat(((ExternalGateProviderPort.PollTerminal) success).terminal().outcome())
                .isEqualTo(ExternalGateProviderPort.GateOutcome.SUCCESS);

        var failed = provider.parsePollResponse(config, response(200,
                "{\"id\": 487, \"status\": \"failed\"}"));
        assertThat(((ExternalGateProviderPort.PollTerminal) failed).terminal().outcome())
                .isEqualTo(ExternalGateProviderPort.GateOutcome.REWORK);

        // canceled/skipped и мусор — НЕ бизнес-вердикт: техническая ошибка
        for (String status : new String[] {"canceled", "skipped", "weird"}) {
            assertThatThrownBy(() -> provider.parsePollResponse(config, response(200,
                            "{\"id\": 487, \"status\": \"" + status + "\"}")))
                    .isInstanceOf(ExternalGateProviderPort.ProtocolException.class)
                    .satisfies(ex -> assertThat(((ExternalGateProviderPort.ProtocolException) ex).isRetryable())
                            .isFalse());
        }
    }

    @Test
    void followUpEvidenceResolvesFailedJobArtifactAndTrace() {
        var config = provider.parseAndValidate(VALID_YAML);
        var terminal = new ExternalGateProviderPort.TerminalResult(
                ExternalGateProviderPort.GateOutcome.REWORK, "failed", 487, null);

        var first = List.of(provider.buildEvidenceRequests(config, terminal, "tok").get(0));
        assertThat(first.get(0).url())
                .isEqualTo("https://gitlab.preview.internal/api/v4/projects/my-group%2Fpayments/pipelines/487/jobs");

        Map<String, ExternalGateProviderPort.ExternalGateHttpResponse> firstPass = Map.of(
                first.get(0).url(),
                response(200, """
                        [ {"id": 11, "name": "build", "status": "success"},
                          {"id": 12, "name": "gate", "status": "failed",
                           "web_url": "https://gitlab.preview.internal/my-group/payments/-/jobs/12"} ]
                        """));
        var followUp = provider.buildFollowUpEvidenceRequests(config, terminal, firstPass, "tok");
        assertThat(followUp).hasSize(2);
        assertThat(followUp.get(0).url())
                .isEqualTo("https://gitlab.preview.internal/api/v4/projects/my-group%2Fpayments/jobs/12/artifacts/hgsdlc-gate-result.json");
        assertThat(followUp.get(1).url())
                .endsWith("/jobs/12/trace");

        // решение: контрактный artifact приоритетнее trace
        firstPass = new java.util.LinkedHashMap<>(firstPass);
        firstPass.put(followUp.get(0).url(), response(200,
                "{\"code\": \"TESTS_FAILED\", \"message\": \"3 tests failed\"}"));
        var decision = provider.buildDecision(config, terminal, firstPass);
        assertThat(decision.outcome()).isEqualTo(ExternalGateProviderPort.GateOutcome.REWORK);
        assertThat(decision.reasonCode()).isEqualTo("TESTS_FAILED");
        assertThat(decision.reasonDetails().path("failed_job_id").asLong()).isEqualTo(12);

        // без artifact — код по умолчанию с excerpt из trace
        var withoutArtifact = new java.util.LinkedHashMap<String, ExternalGateProviderPort.ExternalGateHttpResponse>();
        withoutArtifact.put(followUp.get(0).url(), response(404, ""));
        withoutArtifact.put(followUp.get(1).url(), response(200, "line1\nline2\nFAIL: boom"));
        var fallback = provider.buildDecision(config, terminal, withoutArtifact);
        assertThat(fallback.reasonCode()).isEqualTo("GITLAB_PIPELINE_FAILED");
        assertThat(fallback.reasonDetails().path("trace_excerpt").asText()).contains("FAIL: boom");
    }

    @Test
    void cancelPointsToPipelineCancelEndpoint() {
        var config = provider.parseAndValidate(VALID_YAML);
        var request = provider.buildCancelRequest(config,
                new ExternalGateProviderPort.ProviderExecutionState("PIPELINE",
                        "https://gitlab.preview.internal/api/v4/projects/my-group%2Fpayments/pipelines/487"),
                "tok");
        assertThat(request).isPresent();
        assertThat(request.get().url()).endsWith("/pipelines/487/cancel");
        assertThat(request.get().method()).isEqualTo("POST");

        // чужой locator отменять нельзя
        assertThat(provider.buildCancelRequest(config,
                new ExternalGateProviderPort.ProviderExecutionState("PIPELINE", "https://evil/pipelines/1"),
                "tok")).isEmpty();
    }

    @Test
    void callbackParsesSameContractAsJenkins() {
        var config = provider.parseAndValidate(VALID_YAML);
        var terminal = provider.parseCallback(config,
                "{\"gate_id\": \"00000000-0000-0000-0000-000000000001\", \"building\": false, "
                        + "\"result\": \"failed\", \"pipeline_id\": 487}", "evt");
        assertThat(terminal).isInstanceOf(ExternalGateProviderPort.CallbackTerminal.class);
        assertThat(((ExternalGateProviderPort.CallbackTerminal) terminal).terminal().outcome())
                .isEqualTo(ExternalGateProviderPort.GateOutcome.REWORK);

        var ignored = provider.parseCallback(config,
                "{\"gate_id\": \"x\", \"building\": true, \"result\": null}", "evt");
        assertThat(ignored).isInstanceOf(ExternalGateProviderPort.CallbackIgnored.class);
    }

    private static ExternalGateProviderPort.ExternalGateHttpResponse response(int code, String body) {
        return new ExternalGateProviderPort.ExternalGateHttpResponse(code, Map.of(), body);
    }

    // variables уходят массивом {key, value} — эндпоинт создания пайплайна не принимает объект
    private static String triggerVariable(com.fasterxml.jackson.databind.JsonNode body, String key) {
        for (com.fasterxml.jackson.databind.JsonNode entry : body.path("variables")) {
            if (entry.path("key").asText().equals(key)) {
                return entry.path("value").asText();
            }
        }
        return "";
    }
}
