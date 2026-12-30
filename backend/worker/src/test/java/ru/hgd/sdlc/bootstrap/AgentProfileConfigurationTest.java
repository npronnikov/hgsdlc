package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.env.MockEnvironment;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentProfileConfigurationTest {
    @TempDir Path temp;

    @ParameterizedTest
    @CsvSource({"standalone,,,local", "standalone,local,file,local", "standalone,profile,file,profile",
            "worker,,file,profile", "worker,profile,file,profile", "worker,local,file,error", "worker,,,error",
            "standalone,profile,,error", "standalone,other,file,error", "standalone,local,blank,error",
            "standalone,local,missing,error", "api,profile,missing,api"})
    void appliesRoleDefaultsAndValidatesBeforeStartup(String role, String mode, String file, String expected)
            throws IOException {
        var environment = new MockEnvironment().withProperty("hgsdlc.application.role", role);
        if (mode != null) environment.setProperty("HGSDLC_AGENT_AUTH_MODE", mode);
        if (file != null) {
            var path = temp.resolve("profile.yaml");
            if ("file".equals(file)) {
                Files.writeString(temp.resolve("key"), "fixture");
                Files.writeString(path, "profile".equals(expected)
                        ? "codex: {connection: {baseUrl: https://example.org, apiKeyFile: key, defaultModel: test}}"
                        : "codex: {}");
            }
            environment.setProperty("HGSDLC_AGENT_PROFILE_FILE", "blank".equals(file) ? " " : path.toString());
        }
        var config = new WorkerProcessConfiguration();
        if ("api".equals(expected)) {
            var context = org.mockito.Mockito.mock(org.springframework.context.annotation.ConditionContext.class);
            org.mockito.Mockito.when(context.getEnvironment()).thenReturn(environment);
            assertThat(new RuntimeRole().matches(context, null)).isFalse();
        } else if ("error".equals(expected)) {
            assertThatThrownBy(() -> config.agentProfile(environment)).isInstanceOf(IllegalArgumentException.class);
        } else {
            AgentProfile profile = config.agentProfile(environment);
            assertThat(profile.usesProfile()).isEqualTo("profile".equals(expected));
            if (profile.usesProfile()) assertThat(profile.apiKey("codex")).isEqualTo("fixture");
        }
    }
}
