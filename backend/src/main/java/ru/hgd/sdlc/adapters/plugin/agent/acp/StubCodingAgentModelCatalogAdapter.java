package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;

import java.util.List;

@Component
@Profile({"e2e", "test"})
public class StubCodingAgentModelCatalogAdapter implements CodingAgentModelCatalogPort {
    @Override
    public List<AcpModelInfo> loadModels(String codingAgent) {
        return List.of(new AcpModelInfo("e2e-default", "E2E Default", null));
    }
}
