package ru.hgd.sdlc.application.externalgate.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterRuntimeQueries;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ExternalGateTerminalDecisionServiceTest {
    @Test
    void bulkyEvidenceDoesNotBlowUpStepSummary() throws Exception {
        var mapper = new ObjectMapper();
        var details = mapper.createObjectNode();
        details.put("console_excerpt", "x".repeat(400_000));
        var terminal = new ExternalGateProviderPort.GateDecision(
                ExternalGateProviderPort.GateOutcome.SUCCESS, "JENKINS_SUCCESS", "ok", details);
        var service = new ExternalGateTerminalDecisionService(mock(ExternalGateProviderRegistry.class),
                mock(ExternalHttpTransportPort.class), mock(ExternalGateExchangeJournal.class),
                mock(RunExternalGateBindingRepository.class), mock(ExternalAdapterRuntimeQueries.class),
                mock(SecretStorePort.class), mapper, new ExternalGateProperties());

        String summary = service.buildStepSummary(NodeModel.builder().id("N2NGate").build(),
                "on_success", "POLL", terminal);

        assertThat(summary.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(262144);
        assertThat(summary).contains("\"summary_truncated\":true").doesNotContain("console_excerpt");
        var payload = mapper.readTree(summary);
        assertThat(payload.path("step_id").asText()).isEqualTo("N2NGate");
        assertThat(payload.path("route").asText()).isEqualTo("on_success");
        assertThat(payload.path("reason").path("code").asText()).isEqualTo("JENKINS_SUCCESS");
        assertThat(payload.path("reason").path("resolution_source").asText()).isEqualTo("POLL");
    }
}
