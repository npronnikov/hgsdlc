package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

import static org.assertj.core.api.Assertions.assertThat;

class StepSummaryTaskRefTest {

    private final StepSummaryService service = new StepSummaryService(
            Mockito.mock(JsonSchemaValidator.class),
            new ObjectMapper(),
            Mockito.mock(WorkspacePort.class),
            Mockito.mock(RunWorkspacePaths.class),
            Mockito.mock(JsonPayloads.class)
    );

    @Test
    void extractsTaskRef() {
        String json = "{\"step_id\":\"s1\",\"attempt\":1,\"status\":\"ok\",\"actions\":[],\"task_ref\":\"PROCREDIT-1234\"}";
        assertThat(service.extractStringFromJson(json, "task_ref")).isEqualTo("PROCREDIT-1234");
    }

    @Test
    void returnsNullWhenAbsent() {
        String json = "{\"step_id\":\"s1\",\"attempt\":1,\"status\":\"ok\",\"actions\":[]}";
        assertThat(service.extractStringFromJson(json, "task_ref")).isNull();
    }
}
