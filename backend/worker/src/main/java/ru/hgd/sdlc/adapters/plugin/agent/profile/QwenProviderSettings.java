package ru.hgd.sdlc.adapters.plugin.agent.profile;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** Routing stays in the private CLI home. Project settings contain only public options. */
final class QwenProviderSettings {
    private QwenProviderSettings() {}

    static void configure(ObjectNode settings, String baseUrl, AgentModelCatalog catalog) {
        settings.put("$version", 4);
        settings.putObject("security").putObject("auth")
                .put("selectedType", "anthropic").put("baseUrl", baseUrl);
        settings.withObject("/model").put("name", catalog.initialModel()).put("baseUrl", baseUrl);
        var providers = settings.putObject("modelProviders").putArray("anthropic");
        for (String id : catalog.ids()) {
            providers.addObject().put("id", id).put("name", id)
                    .put("envKey", "OPENAI_API_KEY").put("baseUrl", baseUrl);
        }
    }
}
