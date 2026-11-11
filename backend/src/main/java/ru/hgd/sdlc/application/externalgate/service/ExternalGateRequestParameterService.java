package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.externalgate.model.RequestParameter;
import ru.hgd.sdlc.application.externalgate.model.RequestParameterException;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;

import java.util.List;
import java.util.Map;
import java.util.TreeSet;

@Service
public class ExternalGateRequestParameterService {
    private final StepContextResolver contexts;
    private final ExternalGateProviderRegistry providers;
    private final ExternalGateParameterValueResolver values = new ExternalGateParameterValueResolver();

    public ExternalGateRequestParameterService(StepContextResolver contexts, ExternalGateProviderRegistry providers) {
        this.contexts = contexts;
        this.providers = providers;
    }

    public List<RequestParameter> resolve(ExternalGateProviderPort.ProviderConfig config, RunEntity run) {
        if (config.requestParameters().isEmpty()) return List.of();
        if (run == null) throw new RequestParameterException("TEMPLATE_CONTEXT_UNAVAILABLE", "run");
        Map<String, Object> context = contexts.resolve(run, null);
        return values.resolve(config.requestParameters(), Map.of("run", context.get("run"), "env", context.get("env")));
    }

    public void validate(ExternalAdapterConfigEntity adapter, String nodeId, RunEntity run) {
        try {
            var provider = providers.require(adapter.getProviderType());
            var config = provider.parseAndValidate(adapter.getConfigYaml());
            if (config.requestParameters().isEmpty()) return;
            var resolved = resolve(config, run);
            provider.buildTriggerRequest(config, "", new ExternalGateProviderPort.TriggerContext(
                    null, ExternalGateCompletionMode.POLLING, null,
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
