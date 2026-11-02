package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Реестр провайдеров по строковому типу (jenkins → JenkinsExternalGateProvider). */
@Service
public class ExternalGateProviderRegistry {
    private final Map<String, ExternalGateProviderPort> providersByType;

    public ExternalGateProviderRegistry(List<ExternalGateProviderPort> providers) {
        this.providersByType = (providers == null ? List.<ExternalGateProviderPort>of() : providers)
                .stream()
                .collect(Collectors.toUnmodifiableMap(
                        ExternalGateProviderPort::type,
                        Function.identity(),
                        (left, right) -> left));
    }

    public ExternalGateProviderPort require(String providerType) {
        ExternalGateProviderPort provider = providersByType.get(providerType);
        if (provider == null) {
            throw new ValidationException("Unknown external gate provider type: " + providerType);
        }
        return provider;
    }

    public boolean supports(String providerType) {
        return providersByType.containsKey(providerType);
    }

    public List<ProviderOption> availableProviders() {
        return providersByType.values().stream()
                .map(provider -> new ProviderOption(provider.type(), provider.displayName()))
                .sorted(Comparator.comparing(ProviderOption::type))
                .toList();
    }

    public record ProviderOption(String type, String displayName) {
    }
}
