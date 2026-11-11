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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class ExternalGateRequestParameterServiceTest {
    private final JenkinsExternalGateProvider provider = new JenkinsExternalGateProvider();
    private final ExecutionNodeExecutionRepository nodes = mock(ExecutionNodeExecutionRepository.class);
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
        assertThatThrownBy(() -> restarted.validate(adapter, "gate", storedRun))
                .hasMessageContaining("TEMPLATE_VAR_UNRESOLVED");
    }

    @Test
    void preflightExposesNamesWithoutValuesAndValidationNamesTheParameter() {
        assertThat(parameters.referencedEnvironment(adapter())).containsExactly("NAME", "OPTIONAL");
        var missing = run();
        missing.setEnvironmentJson("{}");
        assertThatThrownBy(() -> parameters.validate(adapter(), "gate", missing))
                .hasMessageContaining("adapter jenkins@test", "node gate", "CUSTOM", "TEMPLATE_VAR_UNRESOLVED")
                .hasMessageNotContaining("${")
                .hasMessageNotContaining("staging");
    }

    @Test
    void unavailableRootsAndNewRunFieldsAreNotExposed() {
        for (String expression : List.of("${run.repositories}", "${run.work_branch}", "${step}")) {
            assertThatThrownBy(() -> parameters.resolve(provider.parseAndValidate(
                    YAML.replace("${run.id}-${env.NAME}", expression)), run()))
                    .hasMessageContaining("TEMPLATE_VAR_UNRESOLVED");
        }
    }

    private ExternalGateRequestParameterService service() {
        return new ExternalGateRequestParameterService(new StepContextResolver(nodes, new ObjectMapper()),
                new ExternalGateProviderRegistry(List.of(provider)));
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
