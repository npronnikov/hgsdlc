package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.settings.CodingAgentCatalogService;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

@RestController
@RequestMapping("/api/settings/coding-agents")
@RequiredArgsConstructor
public class CodingAgentCatalogController {
    private final AuthorizationService authorizationService;
    private final CodingAgentCatalogService catalogService;

    @GetMapping
    public CatalogResponse getCatalog(@AuthenticationPrincipal User user) {
        authorizationService.requireSettingsView(user);
        CodingAgentCatalogService.Catalog catalog = catalogService.catalog();
        return new CatalogResponse(catalog.defaultCodingAgent(), catalog.agents().stream().map(AgentResponse::from).toList(),
                catalog.reservedRepositoryAliases());
    }

    public record CatalogResponse(
            @JsonProperty("default_coding_agent") String defaultCodingAgent,
            List<AgentResponse> agents,
            @JsonProperty("reserved_repository_aliases") List<String> reservedRepositoryAliases
    ) {
    }

    public record AgentResponse(
            String id,
            String label,
            @JsonProperty("subagent_language") String subagentLanguage,
            @JsonProperty("subagent_file_extension") String subagentFileExtension,
            @JsonProperty("subagent_template") String subagentTemplate,
            @JsonProperty("settings_path") String settingsPath,
            @JsonProperty("rules_template_supported") boolean rulesTemplateSupported,
            @JsonProperty("mcp_preview_supported") boolean mcpPreviewSupported
    ) {
        static AgentResponse from(CodingAgentCatalogService.Agent agent) {
            return new AgentResponse(agent.id(), agent.label(), agent.subagentLanguage(), agent.subagentFileExtension(),
                    agent.subagentTemplate(), agent.settingsPath(), agent.rulesTemplateSupported(), agent.mcpPreviewSupported());
        }
    }
}
