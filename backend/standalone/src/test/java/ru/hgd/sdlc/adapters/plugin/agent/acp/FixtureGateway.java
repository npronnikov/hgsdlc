package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentModelCatalog;
import ru.hgd.sdlc.adapters.plugin.agent.profile.GatewayModelClient;

import java.util.List;

final class FixtureGateway {
    private FixtureGateway() {}

    static GatewayModelClient client() {
        var client = Mockito.mock(GatewayModelClient.class);
        Mockito.when(client.load(Mockito.anyString(), Mockito.any())).thenReturn(
                new AgentModelCatalog(List.of("fixture-model", "claude-test-a", "claude-test-b"), "claude-test-a"));
        return client;
    }
}
