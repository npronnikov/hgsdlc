package ru.hgd.sdlc.application.benchmark;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowEnvFieldModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.service.FlowEnvironmentService;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BenchmarkRunEnvTest {
    @Test
    void candidateParametersRequireFlowEnvAndKeepEnteredValue() {
        FlowYamlParser parser = mock(FlowYamlParser.class);
        when(parser.parse("flow yaml")).thenReturn(FlowModel.builder()
                .envFields(List.of(new FlowEnvFieldModel("ticket_number", "Ticket", null))).nodes(List.of(
                NodeModel.builder().type("ai").instruction("Handle ${env.UNDECLARED}").build())).build());
        BenchmarkRunService service = new BenchmarkRunService(null, null, null, null, parser,
                null, null, null, null, null, new FlowEnvironmentService(), null);
        FlowVersion challenger = FlowVersion.builder().flowYaml("flow yaml").build();

        assertThrows(ValidationException.class, () -> service.validatedEnv(challenger, Map.of()));
        assertThrows(ValidationException.class, () -> service.validatedEnv(challenger, Map.of("ticket_number", " ")));
        assertEquals(Map.of("ticket_number", "TICKET-42"),
                service.validatedEnv(challenger, Map.of("ticket_number", " TICKET-42 ", "UNDECLARED", "ignored")));
    }
}
