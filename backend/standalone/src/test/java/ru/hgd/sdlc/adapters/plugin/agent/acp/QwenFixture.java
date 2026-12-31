package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfile;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfileLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

final class QwenFixture {
    static AgentProfile profile(Path directory, String url) throws IOException {
        var yaml = Files.writeString(directory.resolve("profile.yaml"), """
                qwen:
                  auth: {type: apiKeyFile, file: key}
                  settings:
                    security: {auth: {selectedType: anthropic}}
                    model: {name: claude-test-a, baseUrl: "%1$s"}
                    modelProviders:
                      anthropic:
                        - {id: claude-test-a, baseUrl: "%1$s", envKey: OPENAI_API_KEY}
                        - {id: claude-test-b, baseUrl: "%1$s", envKey: OPENAI_API_KEY}
                """.formatted(url));
        return AgentProfileLoader.load(yaml.toString(), "profile", true);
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
