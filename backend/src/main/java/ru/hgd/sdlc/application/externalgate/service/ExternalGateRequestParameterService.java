package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.externalgate.model.RequestParameter;
import ru.hgd.sdlc.application.externalgate.model.RequestParameterException;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

@Service
public class ExternalGateRequestParameterService {
    private final StepContextResolver contexts;
    private final ExternalGateProviderRegistry providers;
    private final RunRepositoryRepository repositories;
    private final ExternalGateProperties properties;
    private final ExternalGateParameterValueResolver values = new ExternalGateParameterValueResolver();

    public ExternalGateRequestParameterService(StepContextResolver contexts, ExternalGateProviderRegistry providers,
                                              RunRepositoryRepository repositories, ExternalGateProperties properties) {
        this.contexts = contexts;
        this.providers = providers;
        this.repositories = repositories;
        this.properties = properties;
    }

    public List<RequestParameter> resolve(ExternalGateProviderPort.ProviderConfig config, RunEntity run) {
        return resolve(config, run, null, null);
    }

    public List<RequestParameter> resolve(ExternalGateProviderPort.ProviderConfig config, RunEntity run,
                                         UUID gateId, String callbackUrl) {
        if (config.requestParameters().isEmpty()) return List.of();
        return resolve(config, run, repositoryContext(run), gateId, callbackUrl);
    }

    private List<Map<String, String>> repositoryContext(RunEntity run) {
        if (run == null) throw new RequestParameterException("TEMPLATE_CONTEXT_UNAVAILABLE", "run");
        return repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId()).stream()
                .map(repository -> Map.of("repo_url", repository.getRepoUrl(), "work_branch", repository.getWorkBranch()))
                .toList();
    }

    private List<RequestParameter> resolve(ExternalGateProviderPort.ProviderConfig config, RunEntity run,
                                          List<Map<String, String>> repositoryContext, UUID gateId, String callbackUrl) {
        if (run == null) throw new RequestParameterException("TEMPLATE_CONTEXT_UNAVAILABLE", "run");
        Map<String, Object> context = contexts.resolve(run, null);
        Map<String, Object> environment = new LinkedHashMap<>();
        if (context.get("env") instanceof Map<?, ?> supplied) {
            supplied.forEach((key, value) -> environment.put(String.valueOf(key), value));
        }
        // Only declared flow inputs are persisted in the run. Adapter references
        // never introduce new inputs; absent values are rendered as empty strings.
        config.requestParameters().forEach(parameter -> values.referencedEnvironment(parameter.value())
                .forEach(key -> environment.putIfAbsent(key, "")));
        return values.resolve(config.requestParameters(), Map.of(
                "run", context.get("run"), "env", environment, "repositories", repositoryContext,
                "gate", Map.of("id", gateId == null ? "" : gateId.toString(),
                        "callback_url", callbackUrl == null ? "" : callbackUrl)));
    }

    public void validate(ExternalAdapterConfigEntity adapter, String nodeId, RunEntity run) {
        validate(adapter, nodeId, run, repositoryContext(run));
    }

    public void validate(ExternalAdapterConfigEntity adapter, String nodeId, RunEntity run,
                         List<Map<String, String>> plannedRepositories) {
        try {
            var provider = providers.require(adapter.getProviderType());
            var config = provider.parseAndValidate(adapter.getConfigYaml());
            ExternalGateRequestParameters.validateCompletion(config, adapter.getCompletionMode());
            if (config.requestParameters().isEmpty()) return;
            // The attempt does not exist during launch validation. Its UUID has the same
            // wire length as the eventual attempt; all run/repository/env data is real.
            UUID plannedGateId = new UUID(0, 0);
            String callbackUrl = adapter.getCompletionMode() == ExternalGateCompletionMode.CALLBACK
                    ? ExternalGateTxService.genericCallbackUrl(properties.getPublicBaseUrl(), run.getId(), plannedGateId)
                    : null;
            var resolved = resolve(config, run, plannedRepositories, plannedGateId, callbackUrl);
            provider.buildTriggerRequest(config, "", new ExternalGateProviderPort.TriggerContext(
                    plannedGateId, adapter.getCompletionMode(), callbackUrl,
                    new ExternalGateProviderPort.RunContextParams(run.getId(), run.getWorkBranch(), Map.of()), resolved));
        } catch (RequestParameterException ex) {
            throw ex.at("adapter " + adapter.getId() + ", node " + nodeId);
        }
    }

    public List<String> referencedEnvironment(ExternalAdapterConfigEntity adapter) {
        var config = providers.require(adapter.getProviderType()).parseAndValidate(adapter.getConfigYaml());
        TreeSet<String> keys = new TreeSet<>();
        config.requestParameters().forEach(parameter -> keys.addAll(values.referencedEnvironment(parameter.value())));
        return List.copyOf(keys);
    }
}
