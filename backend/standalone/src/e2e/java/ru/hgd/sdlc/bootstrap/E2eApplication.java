package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.plugin.agent.acp.StubAcpRuntimeAdapter;
import ru.hgd.sdlc.adapters.plugin.agent.acp.StubCodingAgentModelCatalogAdapter;

@Import({HgdSdlcApplication.class, E2eStubCodingAgentSeed.class, E2eRunEventsSeed.class,
        StubAcpRuntimeAdapter.class, StubCodingAgentModelCatalogAdapter.class})
public class E2eApplication {
    public static void main(String[] args) {
        RoleApplication.run(E2eApplication.class, ApplicationRole.STANDALONE, args);
    }
}
