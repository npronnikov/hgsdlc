package ru.hgd.sdlc.externalgate;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.adapters.externalgate.jenkins.JenkinsExternalGateProvider;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ProviderExecutionState;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JenkinsExternalGateProviderTest {

    private final JenkinsExternalGateProvider provider = new JenkinsExternalGateProvider();

    private static final String VALID_YAML = """
            connection:
              baseUrl: https://jenkins.preview.internal
              username: svc-hgsdlc
            job:
              path: payments/preview-e2e
              parameters:
                ENVIRONMENT: preview
            """;
    private static final String BASE = "https://jenkins.preview.internal/ci";
    private static final String PROXY_YAML = VALID_YAML.replace("https://jenkins.preview.internal", BASE + "/");
    private static final String JOB = BASE + "/job/payments/job/preview-e2e";

    @Test
    void rejectsUnknownRootKeysAndOversizedConfig() {
        String unknownRoot = VALID_YAML + "\nextra_key:\n  something: 1\n";
        assertThatThrownBy(() -> provider.parseAndValidate(unknownRoot))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("Unknown root key")
                .hasMessageContaining("extra_key");

        assertThatThrownBy(() -> provider.parseAndValidate("x".repeat(20_000)))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("exceeds");
    }

    @Test
    void unknownBuildResultIsTechnicalFailureNotRework() {
        // ABORTED/NOT_BUILT/мусор — не бизнес-вердикт: ProtocolException c
        // retryable=false ведёт в technicalFailure (failure-узел), не в rework
        for (String result : new String[] {"ABORTED", "NOT_BUILT", "SOMETHING_ODD"}) {
            assertThatThrownBy(() -> provider.parseCallback(
                            provider.parseAndValidate(VALID_YAML),
                            "{\"building\":false,\"result\":\"" + result + "\"}", "evt"))
                    .isInstanceOf(ExternalGateProviderPort.ProtocolException.class)
                    .satisfies(ex -> assertThat(((ExternalGateProviderPort.ProtocolException) ex).isRetryable())
                            .isFalse());
        }
        // FAILURE и UNSTABLE остаются бизнес-отказами (rework)
        for (String result : new String[] {"FAILURE", "UNSTABLE"}) {
            var outcome = provider.parseCallback(
                    provider.parseAndValidate(VALID_YAML),
                    "{\"building\":false,\"result\":\"" + result + "\"}", "evt");
            assertThat(((ExternalGateProviderPort.CallbackTerminal) outcome).terminal().outcome())
                    .isEqualTo(ExternalGateProviderPort.GateOutcome.REWORK);
        }
    }

    @Test
    void parsesConfigAndRejectsCompletionSectionInYaml() {
        assertThat(provider.parseAndValidate(VALID_YAML)).isNotNull();
        // completion-параметры переехали в поля адаптера (БД): секция в YAML — ошибка
        assertThatThrownBy(() -> provider.parseAndValidate(VALID_YAML + "completion:\n  mode: polling\n"))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("adapter DB fields, not YAML");
        assertThatThrownBy(() -> provider.parseAndValidate(VALID_YAML + "callback:\n  contextPlacement: headers\n"))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("Unknown root key");
    }

    @Test
    void permitsExplicitPreviouslyReservedParameters() {
        String reserved = VALID_YAML.replace("ENVIRONMENT: preview", "HGSDLC_GATE_ID: hack");
        assertThat(((ru.hgd.sdlc.adapters.externalgate.jenkins.JenkinsGateConfig) provider.parseAndValidate(reserved)).userParameters())
                .containsEntry("HGSDLC_GATE_ID", "hack");
    }

    @Test
    void buildsNestedJobUrlAndRunContextParameters() {
        var config = provider.parseAndValidate(VALID_YAML);
        var request = provider.buildTriggerRequest(
                config,
                "secret-token",
                new ExternalGateProviderPort.TriggerContext(
                        UUID.fromString("00000000-0000-0000-0000-000000000001"),
                        ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.POLLING,
                        null,
                        new ExternalGateProviderPort.RunContextParams(
                                UUID.fromString("00000000-0000-0000-0000-000000000002"),
                                "run/abc",
                                Map.of("payments", "run/pay-1", "web", "run/web-1"))));
        assertThat(request.url())
                .isEqualTo("https://jenkins.preview.internal/job/payments/job/preview-e2e/buildWithParameters");
        assertThat(request.body())
                .isEqualTo("ENVIRONMENT=preview");
        // polling-режим: callback-параметров быть не должно
        assertThat(request.body()).doesNotContain("HGSDLC_CALLBACK");
        // секрет уходит в Basic auth, а не в body
        assertThat(request.headers()).containsKey("Authorization");
        assertThat(request.body()).doesNotContain("secret-token");
    }

    @Test
    void callbackModeDoesNotInjectParameters() {
        var config = provider.parseAndValidate(VALID_YAML);
        var request = provider.buildTriggerRequest(
                config, "s", new ExternalGateProviderPort.TriggerContext(
                        UUID.fromString("00000000-0000-0000-0000-000000000003"),
                        ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.CALLBACK,
                        "https://hgsdlc.internal/api/external-gates/callback/jenkins",
                        new ExternalGateProviderPort.RunContextParams(null, "main", Map.of())));
        assertThat(request.body())
                .doesNotContain("HGSDLC_");
        assertThat(request.headers()).doesNotContainKeys("X-HGSDLC-Gate-Id", "X-HGSDLC-Callback-Url");
        // одноразовый токен упразднён: авторизация колбека — API-ключ адаптера
        assertThat(request.body()).doesNotContain("HGSDLC_CALLBACK_TOKEN");
    }

    @Test
    void triggerOutcomeClassifiesAuthAndUnavailable() {
        var config = provider.parseAndValidate(VALID_YAML);
        assertThat(provider.parseTriggerResponse(config,
                        new ExternalGateProviderPort.ExternalGateHttpResponse(201,
                                Map.of("Location", "https://j/queue/item/487/"), null))
                .accepted()).isTrue();
        assertThat(provider.parseTriggerResponse(config,
                        new ExternalGateProviderPort.ExternalGateHttpResponse(401, Map.of(), null))
                .errorCode()).isEqualTo("AUTH_FAILURE");
        assertThat(provider.parseTriggerResponse(config,
                        new ExternalGateProviderPort.ExternalGateHttpResponse(503, Map.of(), null))
                .errorCode()).isEqualTo("PROVIDER_UNAVAILABLE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"queue/item/487", "/queue/item/487/", "/ci/queue/item/487/",
            "http://internal:8080/jenkins/queue/item/487/?trace=abc"})
    void queueLocationAndStoredLocatorUseConfiguredJenkins(String location) {
        var config = provider.parseAndValidate(PROXY_YAML);
        for (int status : new int[] {200, 201}) {
            var trigger = provider.parseTriggerResponse(config,
                    new ExternalGateProviderPort.ExternalGateHttpResponse(status, Map.of("Location", location), null));
            assertThat(trigger.queueUrl()).isEqualTo(BASE + "/queue/item/487/");
        }
        var request = provider.buildPollRequest(config, new ProviderExecutionState("QUEUE", location), "token");
        assertThat(request.url()).isEqualTo(BASE + "/queue/item/487/api/json");
        assertThat(request.headers()).containsKey("Authorization");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/login?from=/queue/item/487/", "/queue/item/2/other", "/queue/item/foo/",
            "https://user:password@other/queue/item/1/", "file:///queue/item/1/", "not a URL"})
    void rejectsInvalidQueueLocationBeforePolling(String location) {
        var config = provider.parseAndValidate(PROXY_YAML);
        var trigger = provider.parseTriggerResponse(config,
                new ExternalGateProviderPort.ExternalGateHttpResponse(201, Map.of("Location", location), null));
        assertThat(trigger.errorCode()).isEqualTo("INVALID_RESPONSE");
        assertThatThrownBy(() -> provider.buildPollRequest(config, new ProviderExecutionState("QUEUE", location), "token"))
                .isInstanceOfSatisfying(ExternalGateProviderPort.ProtocolException.class, failure -> {
                    assertThat(failure.code()).isEqualTo("INVALID_RESPONSE");
                    assertThat(failure.isRetryable()).isFalse();
                    assertThat(failure.getMessage()).doesNotContain(location);
                });
    }

    @Test
    void usesBuildNumberForPollingCancellationAndEvidence() {
        var config = provider.parseAndValidate(PROXY_YAML);
        var expected = new ExternalGateProviderPort.PollPending("BUILD", JOB + "/42");
        assertThat(provider.parsePollResponse(config, response(200, """
                {"executable":{"number":42}}
                """))).isEqualTo(expected);
        assertThat(provider.parsePollResponse(config, response(200, """
                {"building":true,"number":42,"url":"https://other.invalid/job/other/77/"}
                """))).isEqualTo(expected);
        assertThat(provider.parsePollResponse(config, response(200, """
                {"building":true,"url":"/job/payments/job/preview-e2e/42/"}
                """))).isEqualTo(expected);
        for (String locator : List.of("42", "/job/payments/job/preview-e2e/42/",
                "http://internal:8080/jenkins/job/payments/job/preview-e2e/42/", expected.locator())) {
            var state = new ProviderExecutionState("BUILD", locator);
            assertThat(provider.buildPollRequest(config, state, "token").url())
                    .isEqualTo(JOB + "/42/api/json?tree=number,url,building,result");
            assertThat(provider.buildCancelRequest(config, state, "token").orElseThrow().url())
                    .isEqualTo(JOB + "/42/stop");
        }
        var terminal = new ExternalGateProviderPort.TerminalResult(
                ExternalGateProviderPort.GateOutcome.REWORK, "FAILURE", 42, JOB + "/77/");
        assertThat(provider.buildEvidenceRequests(config, terminal, "token")).hasSize(3)
                .allSatisfy(request -> assertThat(request.url()).startsWith(JOB + "/42/"));
        assertThat(provider.buildDecision(config, terminal, Map.of()).reasonDetails().path("build_url").asText())
                .isEqualTo(JOB + "/42");
    }

    @Test
    void acceptsJobNamedJobBehindConfiguredJobPrefix() {
        var config = provider.parseAndValidate("""
                connection: {baseUrl: https://ci.example.test/proxy/job/ci/, username: svc}
                job: {path: job}
                """);
        var pending = (ExternalGateProviderPort.PollPending) provider.parsePollResponse(config,
                response(200, "{\"executable\":{\"number\":42}}"));
        var state = new ProviderExecutionState(pending.phase(), pending.locator());
        assertThat(provider.buildPollRequest(config, state, "token").url())
                .isEqualTo("https://ci.example.test/proxy/job/ci/job/job/42/api/json?tree=number,url,building,result");
    }

    @Test
    void escapedUnicodeJobMatchesStoredLocatorAndUrlOnlyCallback() {
        var config = provider.parseAndValidate("""
                connection: {baseUrl: https://ci.example.test, username: svc}
                job: {path: тест}
                """);
        String locator = "/job/%D1%82%D0%B5%D1%81%D1%82/42/";
        var state = new ProviderExecutionState("BUILD", locator);
        assertThat(provider.buildPollRequest(config, state, "token").url())
                .isEqualTo("https://ci.example.test/job/тест/42/api/json?tree=number,url,building,result");
        var callback = (ExternalGateProviderPort.CallbackTerminal) provider.parseCallback(config,
                "{\"result\":\"FAILURE\",\"build_url\":\"" + locator + "\"}", null);
        assertThat(provider.buildEvidenceRequests(config, callback.terminal(), "token")).hasSize(3)
                .allSatisfy(request -> assertThat(request.url()).startsWith("https://ci.example.test/job/тест/42/"));
    }

    @Test
    void callbackWithOnlyRelativeBuildUrlUsesConfiguredJobForEvidence() {
        var config = provider.parseAndValidate(PROXY_YAML);
        var terminal = new ExternalGateProviderPort.TerminalResult(
                ExternalGateProviderPort.GateOutcome.REWORK, "FAILURE", null, "/job/payments/job/preview-e2e/42/");
        assertThat(provider.buildEvidenceRequests(config, terminal, "token")).hasSize(3)
                .allSatisfy(request -> assertThat(request.url()).startsWith(JOB + "/42/"));
    }

    @ParameterizedTest
    @ValueSource(strings = {JOB + "-other/42/", BASE + "/job/other/job/payments/job/preview-e2e/42/",
            BASE + "/job/payments%2Fjob%2Fpreview-e2e/42/"})
    void rejectsAnotherJobLocatorWithoutABuildNumber(String locator) {
        var config = provider.parseAndValidate(PROXY_YAML);
        var state = new ProviderExecutionState("BUILD", locator);
        assertThatThrownBy(() -> provider.buildPollRequest(config, state, "token"))
                .isInstanceOfSatisfying(ExternalGateProviderPort.ProtocolException.class, failure -> {
                    assertThat(failure.code()).isEqualTo("INVALID_RESPONSE");
                    assertThat(failure.isRetryable()).isFalse();
                });
        assertThat(provider.buildCancelRequest(config, state, "token")).isEmpty();
        var terminal = new ExternalGateProviderPort.TerminalResult(
                ExternalGateProviderPort.GateOutcome.REWORK, "FAILURE", null, locator);
        assertThat(provider.buildEvidenceRequests(config, terminal, "token")).isEmpty();
    }

    @Test
    void pollOutcomeCoversQueuePendingExecutableAndTerminalResults() {
        var config = provider.parseAndValidate(VALID_YAML);
        assertThat(provider.parsePollResponse(config, response(200, """
                {"id": 487, "cancelled": false, "why": "waiting", "executable": null}
                """))).isInstanceOf(ExternalGateProviderPort.PollPending.class);
        assertThat(provider.parsePollResponse(config, response(200, """
                {"id": 487, "executable": {}}
                """))).isEqualTo(new ExternalGateProviderPort.PollPending("QUEUE", null));

        assertThat(provider.parsePollResponse(config, response(200, """
                {"id": 487, "cancelled": false, "executable": {"number": 1924, "url": "https://j/b/1924/"}}
                """)))
                .isEqualTo(new ExternalGateProviderPort.PollPending("BUILD",
                        "https://jenkins.preview.internal/job/payments/job/preview-e2e/1924"));

        assertThat(provider.parsePollResponse(config, response(200, """
                {"building": true, "result": null}
                """))).isInstanceOf(ExternalGateProviderPort.PollPending.class);

        var success = provider.parsePollResponse(config, response(200,
                "{\"building\": false, \"result\": \"SUCCESS\", \"number\": 7}"));
        assertThat(success).isInstanceOf(ExternalGateProviderPort.PollTerminal.class);
        assertThat(((ExternalGateProviderPort.PollTerminal) success).terminal().outcome())
                .isEqualTo(ExternalGateProviderPort.GateOutcome.SUCCESS);

        var unstable = provider.parsePollResponse(config, response(200,
                "{\"building\": false, \"result\": \"UNSTABLE\"}"));
        assertThat(((ExternalGateProviderPort.PollTerminal) unstable).terminal().outcome())
                .isEqualTo(ExternalGateProviderPort.GateOutcome.REWORK);

        // 404 queue item — техническая ошибка протокола LOCATOR_LOST
        assertThatThrownBy(() -> provider.parsePollResponse(config, response(404, null)))
                .isInstanceOf(ExternalGateProviderPort.ProtocolException.class)
                .satisfies(ex -> assertThat(((ExternalGateProviderPort.ProtocolException) ex).code())
                        .isEqualTo("LOCATOR_LOST"));
    }

    @Test
    void rejectsDangerousYamlTagsAndPathTraversal() {
        // YAML-инъекция: произвольные теги SafeConstructor отвергает
        assertThatThrownBy(() -> provider.parseAndValidate(
                "connection:\n  baseUrl: http://j\n  username: u\njob:\n  path: a/b\n"
                        + "extra: !!javax.script.ScriptEngineManager [!!java.net.URL [\"http://evil\"]]\n"))
                .isInstanceOf(ru.hgd.sdlc.domain.shared.ValidationException.class);
        // job.path с traversal отклоняется (защита от выхода за пределы джобы)
        assertThatThrownBy(() -> provider.parseAndValidate(
                "connection:\n  baseUrl: http://j\n  username: u\njob:\n  path: ../other/job\n"))
                .isInstanceOf(ru.hgd.sdlc.domain.shared.ValidationException.class)
                .hasMessageContaining("plain folder/job path");
    }

    @Test
    void callbackParsingIgnoresProgressAndMapsFailureToRework() {
        var config = provider.parseAndValidate(VALID_YAML);
        assertThat(provider.parseCallback(config, "{\"building\": true}", "e1"))
                .isInstanceOf(ExternalGateProviderPort.CallbackIgnored.class);

        var terminal = provider.parseCallback(config,
                "{\"gate_id\": \"x\", \"building\": false, \"result\": \"FAILURE\", \"build_number\": 1924}",
                "e2");
        assertThat(terminal).isInstanceOf(ExternalGateProviderPort.CallbackTerminal.class);
        assertThat(((ExternalGateProviderPort.CallbackTerminal) terminal).terminal().outcome())
                .isEqualTo(ExternalGateProviderPort.GateOutcome.REWORK);
    }

    @Test
    void decisionUsesTestReportCountsForReworkReason() throws Exception {
        var config = provider.parseAndValidate(VALID_YAML);
        var terminal = new ExternalGateProviderPort.TerminalResult(
                ExternalGateProviderPort.GateOutcome.REWORK, "FAILURE", 1924,
                "https://jenkins/job/payments/job/preview-e2e/1924/");
        String report = new ObjectMapper().writeValueAsString(new ObjectMapper().readTree("""
                {"failCount": 3, "passCount": 125, "skipCount": 0,
                 "suites": [{"cases": [
                    {"className": "CheckoutContractTest", "name": "rejectsExpiredCard",
                     "status": "FAILED", "errorDetails": "expected 422 but was 500"},
                    {"className": "OtherTest", "name": "passes", "status": "PASSED"}
                 ]}]}
                """));
        var decision = provider.buildDecision(config, terminal,
                Map.of("https://j/1924/testReport/api/json",
                        new ExternalGateProviderPort.ExternalGateHttpResponse(200, Map.of(), report)));
        assertThat(decision.reasonCode()).isEqualTo("JENKINS_TEST_FAILURE");
        assertThat(decision.reasonMessage()).contains("3 of 128");
        assertThat(decision.reasonDetails().path("tests").path("failed").asInt()).isEqualTo(3);
        assertThat(decision.reasonDetails().path("tests").path("failures").get(0)
                .path("test_name").asText()).isEqualTo("rejectsExpiredCard");
    }

    @Test
    void evidenceRequestsRejectForeignBuildUrlAndRebuildFromNumber() {
        var config = provider.parseAndValidate(VALID_YAML);
        var terminal = new ExternalGateProviderPort.TerminalResult(
                ExternalGateProviderPort.GateOutcome.REWORK, "FAILURE", 7,
                "https://attacker.example/job/x/7/");
        List<ExternalGateProviderPort.ExternalGateHttpRequest> requests =
                provider.buildEvidenceRequests(config, terminal, "token");
        // credential-forwarding: Basic-заголовки едут только на сконфигурированный Jenkins
        assertThat(requests).isNotEmpty();
        requests.forEach(request -> assertThat(request.url())
                .startsWith("https://jenkins.preview.internal/"));
        assertThat(requests.get(0).url())
                .isEqualTo("https://jenkins.preview.internal/job/payments/job/preview-e2e/7"
                        + "/artifact/hgsdlc-gate-result.json");
    }

    @Test
    void evidenceRequestsDroppedWhenForeignUrlAndNoBuildNumber() {
        var config = provider.parseAndValidate(VALID_YAML);
        var terminal = new ExternalGateProviderPort.TerminalResult(
                ExternalGateProviderPort.GateOutcome.REWORK, "FAILURE", null,
                "https://attacker.example/job/x/7/");
        assertThat(provider.buildEvidenceRequests(config, terminal, "token")).isEmpty();
    }

    @Test
    void decisionDoesNotExposeForeignBuildUrl() throws Exception {
        var config = provider.parseAndValidate(VALID_YAML);
        // javascript:-ссылка из внешнего ответа не должна доехать до step_summary
        var terminal = new ExternalGateProviderPort.TerminalResult(
                ExternalGateProviderPort.GateOutcome.REWORK, "UNSTABLE", 33,
                "javascript:alert(document.domain)");
        var decision = provider.buildDecision(config, terminal, Map.of());
        assertThat(decision.reasonDetails().path("build_url").asText(""))
                .isEqualTo("https://jenkins.preview.internal/job/payments/job/preview-e2e/33");
        assertThat(decision.reasonDetails().path("report_url").asText(""))
                .isEqualTo("https://jenkins.preview.internal/job/payments/job/preview-e2e/33/testReport/");
    }

    private static ExternalGateProviderPort.ExternalGateHttpResponse response(int code, String body) {
        return new ExternalGateProviderPort.ExternalGateHttpResponse(code, Map.of(), body);
    }
}
