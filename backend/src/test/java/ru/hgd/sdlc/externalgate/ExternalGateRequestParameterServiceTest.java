package ru.hgd.sdlc.externalgate;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.externalgate.jenkins.JenkinsExternalGateProvider;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateProviderRegistry;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRequestParameterService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;

import java.util.List;
import java.util.Map;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import static org.mockito.Mockito.when;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class ExternalGateRequestParameterServiceTest {
    private final JenkinsExternalGateProvider provider = new JenkinsExternalGateProvider();
    private final ExecutionNodeExecutionRepository nodes = mock(ExecutionNodeExecutionRepository.class);
    private final RunRepositoryRepository repositories = mock(RunRepositoryRepository.class);
    private final ExternalGateRequestParameterService parameters = service();
    private static final String YAML = """
            connection: {baseUrl: 'https://jenkins.example', username: svc}
            job: {path: build}
            request:
              parameters:
                - {name: CUSTOM, value: '${run.id}-${env.NAME}', in: body}
                - {name: OPTIONAL, value: '${env.OPTIONAL!"default"}', in: query}
            """;

    @Test
    void usesExistingContextWithoutQueryingStepHistory() {
        var run = run();
        var resolved = parameters.resolve(provider.parseAndValidate(YAML), run);
        assertThat(resolved.getFirst().value()).isEqualTo(run.getId() + "-staging");
        assertThat(resolved.get(1).value()).isEqualTo("default");
        verifyNoInteractions(nodes);
    }

    @Test
    void replayAfterServiceRestartUsesBindingAndPersistedInputs() {
        String bindingYaml = YAML;
        var storedRun = run();
        var first = parameters.resolve(provider.parseAndValidate(bindingYaml), storedRun);
        // Editing the live adapter does not change the persisted binding used by dispatch.
        var adapter = adapter();
        adapter.setConfigYaml(YAML.replace("env.NAME", "env.OTHER"));
        var restarted = service();
        assertThat(restarted.resolve(provider.parseAndValidate(bindingYaml), storedRun)).isEqualTo(first);
        assertThatThrownBy(() -> restarted.resolve(provider.parseAndValidate(adapter.getConfigYaml()), storedRun))
                .hasMessageContaining("TEMPLATE_VAR_UNRESOLVED");
    }

    @Test
    void missingRequiredAdapterInputFailsValidationWithoutExposingValues() {
        assertThat(parameters.referencedEnvironment(adapter())).containsExactly("NAME", "OPTIONAL");
        var missing = run();
        missing.setEnvironmentJson("{}");
        assertThatThrownBy(() -> parameters.validate(adapter(), "gate", missing))
                .hasMessageContaining("TEMPLATE_VAR_UNRESOLVED").hasMessageContaining("node gate");
        assertThatThrownBy(() -> parameters.resolve(provider.parseAndValidate(YAML), missing))
                .hasMessageContaining("TEMPLATE_VAR_UNRESOLVED");
        assertThat(missing.getEnvironmentJson()).isEqualTo("{}");
    }

    @Test
    void missingBracketReferenceUsesTemplateFallback() {
        var config = provider.parseAndValidate(YAML.replace("${run.id}-${env.NAME}",
                "${env[\"KEY\"]!\"some-text-value\"}"));
        assertThat(parameters.resolve(config, run()).getFirst().value()).isEqualTo("some-text-value");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"body,dot", "query,dot", "header,dot", "body,bracket", "query,bracket", "header,bracket"})
    void environmentMatrixIsIdenticalInValidationAndDispatch(String location, String notation) throws Exception {
        String reference = notation.equals("dot") ? "env.KEY" : "env[\"KEY\"]";
        for (String environment : List.of("{}", "{\"KEY\":null}", "{\"KEY\":\"\"}",
                "{\"KEY\":\" value \"}", "{\"KEY\":0}", "{\"KEY\":false}",
                "{\"KEY\":[1,2]}", "{\"KEY\":{\"a\":1}}")) {
            var run = run();
            run.setEnvironmentJson(environment);
            Object value = new ObjectMapper().readTree(environment).get("KEY");
            boolean absent = value == null || ((com.fasterxml.jackson.databind.JsonNode) value).isNull();
            for (boolean fallback : List.of(false, true)) {
                String expression = "${" + reference + (fallback ? "!\"default\"" : "") + "}";
                String yaml = "connection: {baseUrl: 'https://jenkins.example', username: svc}\njob: {path: build}\n"
                        + "request:\n  parameters:\n    - {name: CUSTOM, value: '" + expression + "', in: " + location + "}\n";
                var adapter = adapter();
                adapter.setConfigYaml(yaml);
                if (absent && !fallback) {
                    assertThatThrownBy(() -> parameters.validate(adapter, "gate", run)).hasMessageContaining("TEMPLATE_VAR_UNRESOLVED");
                    assertThatThrownBy(() -> parameters.resolve(provider.parseAndValidate(yaml), run)).hasMessageContaining("TEMPLATE_VAR_UNRESOLVED");
                } else {
                    parameters.validate(adapter, "gate", run);
                    String expected = absent ? "default" : ((com.fasterxml.jackson.databind.JsonNode) value).isTextual()
                            ? ((com.fasterxml.jackson.databind.JsonNode) value).asText() : value.toString();
                    assertThat(parameters.resolve(provider.parseAndValidate(yaml), run).getFirst().value()).isEqualTo(expected);
                }
            }
        }
    }

    @Test
    void unavailableRootsAndNewRunFieldsAreNotExposed() {
        for (String expression : List.of("${run.repositories}", "${run.work_branch}", "${step}")) {
            assertThatThrownBy(() -> parameters.resolve(provider.parseAndValidate(
                    YAML.replace("${run.id}-${env.NAME}", expression)), run()))
                    .hasMessageContaining("TEMPLATE_VAR_UNRESOLVED");
        }
    }

    @Test
    void repositoriesUsePersistedUrlsAndBranchesWithoutAliases() throws Exception {
        var run = run();
        when(repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId())).thenReturn(List.of(
                RunRepositoryEntity.builder().alias("internal-backend").repoUrl("ssh://git/actual-backend.git")
                        .workBranch("custom/backend").build(),
                RunRepositoryEntity.builder().alias("web").repoUrl("https://git/frontend.git")
                        .workBranch("debug/123").build()));
        var config = provider.parseAndValidate(YAML.replace("${run.id}-${env.NAME}", "${repositories}"));
        var resolved = parameters.resolve(config, run);
        var json = new ObjectMapper().readTree(resolved.getFirst().value());
        assertThat(json.size()).isEqualTo(2);
        assertThat(json.get(0).path("repo_url").asText()).isEqualTo("ssh://git/actual-backend.git");
        assertThat(json.get(0).path("work_branch").asText()).isEqualTo("custom/backend");
        assertThat(json.get(1).path("work_branch").asText()).isEqualTo("debug/123");
        assertThat(json.get(0).has("alias")).isFalse();
    }

    @Test
    void launchValidationUsesPlannedRepositoriesBeforePersistence() {
        var adapter = adapter();
        adapter.setConfigYaml(YAML.replace("${run.id}-${env.NAME}", "${repositories[0].work_branch}"));
        parameters.validate(adapter, "gate", run(), List.of(Map.of(
                "repo_url", "ssh://git/backend.git", "work_branch", "custom/branch")));
        verifyNoInteractions(repositories);
    }

    @Test
    void callbackUsesActualAttemptUrlAndRequiresExplicitParameter() {
        var adapter = adapter();
        adapter.setCompletionMode(ExternalGateCompletionMode.CALLBACK);
        assertThatThrownBy(() -> parameters.validate(adapter, "gate", run()))
                .hasMessageContaining("CALLBACK_PARAMETER_REQUIRED");
        String yaml = YAML.replace("${run.id}-${env.NAME}", "${gate.callback_url}");
        var attempt = UUID.randomUUID();
        String url = "https://hg.example/api/external-gates/callback/run/" + attempt;
        var resolved = parameters.resolve(provider.parseAndValidate(yaml), run(), attempt, url);
        assertThat(resolved.getFirst().value()).isEqualTo(url);
    }

    private ExternalGateRequestParameterService service() {
        return new ExternalGateRequestParameterService(new StepContextResolver(nodes, new ObjectMapper()),
                new ExternalGateProviderRegistry(List.of(provider)), repositories, new ExternalGateProperties());
    }

    private static RunEntity run() {
        return RunEntity.builder().id(UUID.randomUUID()).flowCanonicalName("flow@1")
                .targetBranch("main").workBranch("run/123").createdBy("user")
                .featureRequest("task").environmentJson("{\"NAME\":\"staging\"}").build();
    }

    private static ExternalAdapterConfigEntity adapter() {
        return ExternalAdapterConfigEntity.builder().id("jenkins@test").providerType("jenkins")
                .configYaml(YAML).build();
    }
}
