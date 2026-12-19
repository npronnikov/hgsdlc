package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.springframework.context.annotation.Profile;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.port.out.AcpModelCatalogProbe;

import java.util.List;

@Profile({"e2e", "test"})
public class StubCodingAgentModelCatalogAdapter implements AcpModelCatalogProbe {
    @Override
    public List<AcpModelInfo> probeModels(String codingAgent) {
        return List.of(new AcpModelInfo("e2e-default", "E2E Default", null));
    }
}
