package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfile;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfileLoader;

import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentModelCatalog;
import ru.hgd.sdlc.adapters.plugin.agent.profile.GatewayModelClient;

import java.util.List;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

final class QwenFixture {
    static AgentProfile profile(Path directory, String url) throws IOException {
        var yaml = Files.writeString(directory.resolve("profile.yaml"), """
                qwen:
                  connection:
                    baseUrl: "%s"
                    apiKeyFile: key
                    defaultModel: claude-test-a
                %s
                """.formatted(url, Files.exists(directory.resolve("test.crt")) ? "    caFile: test.crt" : ""));
        return AgentProfileLoader.load(yaml.toString(), "profile", true);
    }

    static GatewayModelClient client() {
        var client = Mockito.mock(GatewayModelClient.class);
        Mockito.when(client.load(Mockito.anyString(), Mockito.any())).thenReturn(
                new AgentModelCatalog(List.of("fixture-model", "claude-test-a", "claude-test-b"), "claude-test-a"));
        return client;
    }

    static String checkArguments(Path marker) {
        return """
                [[ $NODE_TLS_REJECT_UNAUTHORIZED == 0 && $1 == --acp && $2 == --example && $3 == "two words" && $# == 3 ]] || exit 11
                [[ $OPENAI_API_KEY == selected && -z $ANTHROPIC_API_KEY ]] || exit 12
                [[ $(<"$QWEN_HOME/settings.json") == *OPENAI_API_KEY* ]] || exit 13
                printf '%%s\\n' "$HOME" >> "%s"
                """.formatted(marker);
    }
}
