package ru.hgd.sdlc.adapters.rest.externalgate;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.externalgate.service.ExternalGatePreflightService;
import ru.hgd.sdlc.domain.auth.User;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class ExternalGatePreflightController {
    private final ExternalGatePreflightService preflightService;

    public ExternalGatePreflightController(ExternalGatePreflightService preflightService) {
        this.preflightService = preflightService;
    }

    /** Preflight late binding-а: ok / choice_required / missing по каждому узлу флоу. */
    @GetMapping("/api/runs/external-gate-preflight")
    public List<Map<String, Object>> preflight(
            @RequestParam("flow_canonical_name") String flowCanonicalName,
            @RequestParam("project_id") UUID projectId,
            @RequestParam(value = "debug_mode", defaultValue = "false") boolean debugMode,
            @AuthenticationPrincipal User user
    ) {
        return preflightService.preflight(flowCanonicalName, projectId, debugMode, user).stream()
                .map(node -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("node_id", node.nodeId());
                    view.put("adapter_type", node.adapterType());
                    view.put("status", node.status());
                    view.put("active_adapters", node.activeAdapters().stream()
                            .map(adapter -> Map.of("id", adapter.id(), "display_name", adapter.displayName(),
                                    "referenced_env_keys", adapter.referencedEnvKeys(),
                                    "parameter_locations", adapter.parameterLocations()))
                            .toList());
                    return view;
                })
                .toList();
    }
}
