package ru.hgd.sdlc.adapters.plugin.agent.profile;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentModelCatalogTest {
    @Test
    void preservesGatewayCaseAndOrderAndPrefersExactMatch() {
        var ids = List.of("first", "glm-5.2", "first", "", " ");
        var catalog = AgentModelCatalog.select(ids, "GLM-5.2");
        assertThat(catalog.ids()).containsExactly("first", "glm-5.2");
        assertThat(catalog.initialModel()).isEqualTo("glm-5.2");
        assertThat(AgentModelCatalog.select(ids, "missing").initialModel()).isEqualTo("first");
        assertThat(AgentModelCatalog.select(List.of("A", "a"), "a").initialModel()).isEqualTo("a");
        assertThatThrownBy(() -> AgentModelCatalog.select(List.of("AA", "aa"), "Aa"))
                .hasMessageContaining("AMBIGUOUS");
    }

    @Test
    void mapsOnlyKnownVariantsToExactGatewayIds() {
        var catalog = AgentModelCatalog.select(List.of("first", "second", "third"), "second");
        assertThat(catalog.providerId("qwen", "second(anthropic)")).isEqualTo("second");
        assertThat(catalog.providerId("gigacode", "third(anthropic)")).isEqualTo("third");
        assertThat(catalog.providerId("qwen", "first(openai)")).isNull();
        assertThat(catalog.providerId("claude", "first(anthropic)")).isNull();
        assertThat(catalog.providerId("claude", "first")).isEqualTo("first");
        assertThat(catalog.providerId("codex", "first")).isEqualTo("first");
        assertThat(catalog.providerId("codex", "builtin")).isNull();
        assertThat(catalog.providerId("codex", "first[none]")).isEqualTo("first");
        assertThat(catalog.providerId("codex", "first[]")).isNull();
        assertThat(catalog.providerId("codex", "first[invalid]")).isNull();
        assertThat(catalog.providerId("codex", "builtin[high]")).isNull();
    }
}
