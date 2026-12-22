package ru.hgd.sdlc.externalgate;

import ru.hgd.sdlc.application.externalgate.service.ExternalGateRunViews;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.hgd.sdlc.adapters.rest.externalgate.ExternalGateRunController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExchangeRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchRetry;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ExternalGateRunControllerTest {

    @Test
    void masksHistoricalExchangeFieldsBeforeReturningThemForDisplayAndCopy() throws Exception {
        var run = execution(UUID.randomUUID(), UUID.randomUUID());
        var repository = mock(ExternalGateExecutionRepository.class);
        when(repository.findById(run.getId())).thenReturn(Optional.of(run));
        var journal = mock(ExternalGateExchangeRepository.class);
        var exchange = ExternalGateExchangeEntity.builder()
                .id(UUID.randomUUID()).sequenceNo(1).createdAt(Instant.now())
                .requestUrl("https://example.test/trigger?token=fake-query")
                .requestHeadersJson("{\"Authorization\":\"Bearer fake-header\"}")
                .requestBody("password='fake request'")
                .responseBody("""
                        {"nested":{"apiToken":"fake-body","ok":true},
                         "variables":[{"key":"PASSWORD","value":"fake-variable"}]}
                        """)
                .observation("token=fake-observation").build();
        when(journal.findByExecutionIdOrderBySequenceNo(run.getId())).thenReturn(List.of(exchange));
        var response = controller(repository, journal)
                .perform(get("/api/external-gates/executions/{executionId}/exchanges", run.getId()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain("fake", "request'").contains("<redacted>", "example.test/trigger");
        var json = new ObjectMapper();
        assertThat(json.readTree(json.readTree(response).get(0).path("response_body").asText())
                .path("nested").path("ok").asBoolean()).isTrue();
    }

    @Test
    void runGatesFiltersByRequestedNodeExecution() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID firstNodeExecutionId = UUID.randomUUID();
        UUID selectedNodeExecutionId = UUID.randomUUID();
        ExternalGateExecutionEntity first = execution(runId, firstNodeExecutionId);
        ExternalGateExecutionEntity selected = execution(runId, selectedNodeExecutionId);
        ExternalGateExecutionRepository repository = mock(ExternalGateExecutionRepository.class);
        when(repository.findByRunId(runId)).thenReturn(List.of(first, selected));
        when(repository.findByNodeExecutionId(selectedNodeExecutionId)).thenReturn(Optional.of(selected));

        MockMvc mvc = controller(repository);
        mvc.perform(get("/api/runs/{runId}/external-gates", runId)
                        .param("nodeExecutionId", selectedNodeExecutionId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(selected.getId().toString()));
    }

    @Test
    void runGatesWithoutFilterStillListsAllRunExecutions() throws Exception {
        UUID runId = UUID.randomUUID();
        ExternalGateExecutionEntity first = execution(runId, UUID.randomUUID());
        ExternalGateExecutionEntity second = execution(runId, UUID.randomUUID());
        ExternalGateExecutionRepository repository = mock(ExternalGateExecutionRepository.class);
        when(repository.findByRunId(runId)).thenReturn(List.of(first, second));

        controller(repository).perform(get("/api/runs/{runId}/external-gates", runId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)));
    }

    @Test
    void runGatesDoesNotReturnNodeExecutionFromAnotherRun() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID nodeExecutionId = UUID.randomUUID();
        ExternalGateExecutionRepository repository = mock(ExternalGateExecutionRepository.class);
        when(repository.findByNodeExecutionId(nodeExecutionId))
                .thenReturn(Optional.of(execution(UUID.randomUUID(), nodeExecutionId)));

        controller(repository).perform(get("/api/runs/{runId}/external-gates", runId)
                        .param("nodeExecutionId", nodeExecutionId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    private static MockMvc controller(ExternalGateExecutionRepository repository) {
        return controller(repository, mock(ExternalGateExchangeRepository.class));
    }

    private static MockMvc controller(ExternalGateExecutionRepository repository, ExternalGateExchangeRepository journal) {
        return MockMvcBuilders.standaloneSetup(new ExternalGateRunController(
                new ExternalGateRunViews(repository, journal, mock(ExternalGateDispatchRetry.class)),
                mock(ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository.class),
                mock(AuthorizationService.class),
                new ObjectMapper())).build();
    }

    private static ExternalGateExecutionEntity execution(UUID runId, UUID nodeExecutionId) {
        Instant now = Instant.now();
        return ExternalGateExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeExecutionId(nodeExecutionId)
                .nodeId("shared-gate-node")
                .adapterId("jenkins@test")
                .providerType("jenkins")
                .completionMode(ExternalGateCompletionMode.POLLING)
                .status(ExternalGateExecutionStatus.WAITING)
                .deadlineAt(now.plusSeconds(60))
                .startedAt(now)
                .build();
    }
}
