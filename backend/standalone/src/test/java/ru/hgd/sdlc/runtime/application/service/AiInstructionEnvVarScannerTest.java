package ru.hgd.sdlc.runtime.application.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.service.AiInstructionEnvVarScanner;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AiInstructionEnvVarScannerTest {
    private final AiInstructionEnvVarScanner scanner = new AiInstructionEnvVarScanner();

    @Test
    void commandVariablesWithoutDefaultsAreRequired() {
        FlowModel flow = FlowModel.builder().nodes(List.of(
                NodeModel.builder().type("command").instruction("Write ${env.QA_VALUE} and ${env[\"TEAM\"]}").build(),
                NodeModel.builder().type("external_command").instruction("Use ${env.LEGACY}").build(),
                NodeModel.builder().type("human_input").instruction("Ignore ${env.GATE}").build()
        )).build();

        assertEquals(Set.of("QA_VALUE", "TEAM", "LEGACY"), scanner.collectRequiredEnvVars(flow));
    }

    @Test
    void defaultedVariablesAreOptionalUnlessAlsoUsedWithoutDefault() {
        FlowModel flow = FlowModel.builder().nodes(List.of(
                NodeModel.builder().type("command")
                        .instruction("${env.OPTIONAL!'default'} ${env[\"OTHER\"] ! \"fallback\"} "
                                + "${env.REQUIRED!'default'} ${env.REQUIRED}").build()
        )).build();

        assertEquals(Set.of("REQUIRED"), scanner.collectRequiredEnvVars(flow));
    }
}
