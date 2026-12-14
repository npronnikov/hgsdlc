package ru.hgd.sdlc.adapters.rest.externalgate;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateProviderRegistry;

import java.util.List;

/** Provider metadata for authenticated Flow editors and project settings. */
@RestController
public class ExternalGateProviderController {
    private final ExternalGateProviderRegistry registry;

    public ExternalGateProviderController(ExternalGateProviderRegistry registry) {
        this.registry = registry;
    }

    @GetMapping("/api/external-gates/providers")
    public List<ProviderResponse> list() {
        return registry.availableProviders().stream()
                .map(provider -> new ProviderResponse(provider.type(), provider.displayName()))
                .toList();
    }

    public record ProviderResponse(String type,
                                   @com.fasterxml.jackson.annotation.JsonProperty("display_name") String displayName) {
    }
}
